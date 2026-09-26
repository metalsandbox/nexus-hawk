package com.example.nexushawk

import android.content.Context
import android.util.Log
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

class WebRtcManager(context: Context) {
    private val peers = Collections.synchronizedMap(mutableMapOf<String, PeerConnection>())
    private val factory: PeerConnectionFactory
    private val videoSource: org.webrtc.VideoSource
    private val observer: CapturerObserver
    private val videoTrack: org.webrtc.VideoTrack
    private val closed = AtomicBoolean(false)
    @Volatile private var outputWidth = 640
    @Volatile private var outputHeight = 480

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(null, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(null))
            .createPeerConnectionFactory()
        videoSource = factory.createVideoSource(false)
        videoSource.adaptOutputFormat(640, 480, 5)
        observer = videoSource.capturerObserver
        observer.onCapturerStarted(true)
        videoTrack = factory.createVideoTrack("nexus-hawk-video", videoSource)
    }

    fun onFrame(frame: CameraFrame) {
        if (closed.get() || peers.isEmpty()) return
        if (frame.width != outputWidth || frame.height != outputHeight) {
            outputWidth = frame.width; outputHeight = frame.height
            videoSource.adaptOutputFormat(outputWidth, outputHeight, 5)
        }
        val buffer = JavaI420Buffer.allocate(frame.width, frame.height)
        copyPlane(frame.y, frame.width, frame.height, frame.yRowStride, frame.yPixelStride, buffer.dataY, buffer.strideY)
        copyPlane(frame.u, (frame.width + 1) / 2, (frame.height + 1) / 2, frame.uRowStride, frame.uPixelStride, buffer.dataU, buffer.strideU)
        copyPlane(frame.v, (frame.width + 1) / 2, (frame.height + 1) / 2, frame.vRowStride, frame.vPixelStride, buffer.dataV, buffer.strideV)
        val videoFrame = VideoFrame(buffer, 0, frame.timestampNs)
        observer.onFrameCaptured(videoFrame)
        videoFrame.release()
    }

    fun answer(offerSdp: String, remoteAddress: String): String {
        require(offerSdp.length in 1..MAX_SDP) { "Invalid SDP size" }
        require(peers.size < MAX_PEERS) { "Viewer limit reached" }
        val lanCandidates = rewrittenMdnsCandidates(offerSdp, remoteAddress)
        Log.i(TAG, "WebRTC offer candidates=${candidateCount(offerSdp)} lanCandidates=${lanCandidates.size}")
        val id = UUID.randomUUID().toString()
        val iceDone = CountDownLatch(1)
        val peer = factory.createPeerConnection(
            PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
                enableIceGatheringOnAnyAddressPorts = true
                portAllocatorFlags = PeerConnection.PORTALLOCATOR_ENABLE_ANY_ADDRESS_PORTS
            }, observer(id, iceDone)
        ) ?: error("Could not create peer connection")
        peers[id] = peer
        peer.addTrack(videoTrack, listOf("nexus-hawk")) ?: error("Could not add video track")

        val setRemote = AwaitSdp()
        peer.setRemoteDescription(setRemote, SessionDescription(SessionDescription.Type.OFFER, offerSdp))
        setRemote.awaitSet()
        lanCandidates.forEach { peer.addIceCandidate(it) }
        val createAnswer = AwaitSdp()
        peer.createAnswer(createAnswer, MediaConstraints())
        val answer = createAnswer.awaitCreate()
        val setLocal = AwaitSdp()
        peer.setLocalDescription(setLocal, answer)
        setLocal.awaitSet()
        iceDone.await(5, TimeUnit.SECONDS)
        val local = peer.localDescription?.description ?: answer.description
        Log.i(TAG, "WebRTC answer candidates=${candidateCount(local)}")
        return local
    }

    fun stats(): String = "webrtcPeers=${peers.size}"

    fun wantsFrames(): Boolean = !closed.get() && peers.isNotEmpty()

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        observer.onCapturerStopped()
        synchronized(peers) { peers.values.forEach { it.close(); it.dispose() }; peers.clear() }
        videoTrack.dispose()
        videoSource.dispose()
        factory.dispose()
    }

    private fun observer(id: String, iceDone: CountDownLatch) = object : PeerConnection.Observer {
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) { if (state == PeerConnection.IceGatheringState.COMPLETE) iceDone.countDown() }
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            Log.i(TAG, "WebRTC peer=$id ICE=$state")
            if (state == PeerConnection.IceConnectionState.FAILED || state == PeerConnection.IceConnectionState.CLOSED || state == PeerConnection.IceConnectionState.DISCONNECTED) removePeer(id)
        }
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceCandidate(candidate: IceCandidate) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) = Unit
    }

    private fun removePeer(id: String) { peers.remove(id)?.let { it.close(); it.dispose() } }

    private fun copyPlane(source: java.nio.ByteBuffer, width: Int, height: Int, sourceStride: Int, pixelStride: Int, target: java.nio.ByteBuffer, targetStride: Int) {
        if (pixelStride == 1) for (row in 0 until height) {
            val input = source.duplicate().apply { position(row * sourceStride); limit(row * sourceStride + width) }
            target.position(row * targetStride); target.put(input)
        } else for (row in 0 until height) for (column in 0 until width) {
            target.put(row * targetStride + column, source.get(row * sourceStride + column * pixelStride))
        }
    }

    private fun rewrittenMdnsCandidates(sdp: String, remoteAddress: String): List<IceCandidate> {
        val address = remoteAddress.substringAfterLast(":")
        var mLine = -1
        var mid = "0"
        val candidates = mutableListOf<IceCandidate>()
        sdp.lineSequence().forEach { raw ->
            val line = raw.trimEnd('\r')
            if (line.startsWith("m=")) mLine++
            if (line.startsWith("a=mid:")) mid = line.substringAfter("a=mid:")
            if (!line.startsWith("a=candidate:") || !line.contains(" typ host")) return@forEach
            val parts = line.removePrefix("a=").split(' ').toMutableList()
            if (parts.size > 4 && parts[4].endsWith(".local", ignoreCase = true)) {
                parts[4] = address
                candidates += IceCandidate(mid, mLine.coerceAtLeast(0), parts.joinToString(" "))
            }
        }
        return candidates
    }

    private fun candidateCount(sdp: String) = sdp.lineSequence().count { it.startsWith("a=candidate:") }

    private class AwaitSdp : SdpObserver {
        private val latch = CountDownLatch(1)
        private val description = AtomicReference<SessionDescription?>()
        private val error = AtomicReference<String?>()
        override fun onCreateSuccess(value: SessionDescription) { description.set(value); latch.countDown() }
        override fun onSetSuccess() { latch.countDown() }
        override fun onCreateFailure(message: String) { error.set(message); latch.countDown() }
        override fun onSetFailure(message: String) { error.set(message); latch.countDown() }
        fun awaitCreate(): SessionDescription { await(); return description.get() ?: error("SDP answer missing") }
        fun awaitSet() = await()
        private fun await() {
            check(latch.await(8, TimeUnit.SECONDS)) { "SDP operation timed out" }
            error.get()?.let { throw IllegalStateException(it) }
        }
    }

    companion object {
        private const val TAG = "NexusHawk"
        private const val MAX_SDP = 128 * 1024
        private const val MAX_PEERS = 2
    }
}
