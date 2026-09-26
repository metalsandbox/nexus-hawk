package com.example.nexushawk

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.io.ByteArrayOutputStream

data class CameraFrame(
    val y: java.nio.ByteBuffer, val u: java.nio.ByteBuffer, val v: java.nio.ByteBuffer,
    val yRowStride: Int, val uRowStride: Int, val vRowStride: Int,
    val yPixelStride: Int, val uPixelStride: Int, val vPixelStride: Int,
    val width: Int, val height: Int, val timestampNs: Long
)

class CameraCore(private val context: Context) {
    private val eventStore = EventStore(context)
    private val eventManager = EventManager(context, eventStore)
    private val recorder = SegmentedRecorder(context, object : SegmentedRecorder.Listener {
        override fun onSegmentStarted(path: String, startedAtMs: Long) {
            eventStore.startRecording(path, startedAtMs)
        }

        override fun onSegmentCompleted(path: String, endedAtMs: Long, sizeBytes: Long) {
            eventStore.closeRecording(path, endedAtMs, sizeBytes)
        }
    })
    private val motionDetector = MotionDetector()
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val cameraThread = HandlerThread("NexusHawkCamera").apply { start() }
    private val codecThread = HandlerThread("NexusHawkCodec").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val codecHandler = Handler(codecThread.looper)
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var codec: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private val draining = AtomicBoolean(false)
    private val encodedFrames = AtomicLong(0)
    private val yuvFrames = AtomicLong(0)
    private val lastEncodedFrameMs = AtomicLong(0)
    private val lastYuvFrameMs = AtomicLong(0)
    private val recoveryScheduled = AtomicBoolean(false)
    private val recoveryCount = AtomicLong(0)
    private val pipelineGeneration = AtomicLong(0)
    private val pipelineStartedMs = AtomicLong(0)
    @Volatile private var preparedGeneration = 0L
    private var lastYuvAcceptedNs = 0L
    private var selectedFacing = CameraCharacteristics.LENS_FACING_BACK
    @Volatile private var selectedConfig = VideoConfig(CameraCharacteristics.LENS_FACING_BACK, 640, 480, 15, "OMX.qcom.video.encoder.avc")
    @Volatile private var lastMotion = MotionResult(0.0, false, 0, 0, "none", 0.0)
    @Volatile private var active = false
    @Volatile private var frameSink: ((CameraFrame) -> Unit)? = null
    @Volatile private var frameWanted: (() -> Boolean)? = null
    @Volatile private var systemEventSink: ((String, String) -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun start(facing: Int): Long {
        return start(VideoConfigManager(context).load().let { if (it.facing == facing) it else VideoConfigManager(context).defaultConfig(facing) })
    }

    @SuppressLint("MissingPermission")
    fun start(config: VideoConfig): Long {
        active = true
        val generation = pipelineGeneration.incrementAndGet()
        recoveryScheduled.set(false)
        cameraHandler.post {
            stopPipeline()
            selectedFacing = config.facing
            selectedConfig = config
            try {
                val cameraId = findCamera(config.facing)
                prepareEncoder(config)
                prepareImageReader(config)
                preparedGeneration = generation
                cameraManager.openCamera(cameraId, cameraCallback, cameraHandler)
                Log.i(TAG, "Opening camera id=$cameraId config=$config")
            } catch (error: Throwable) {
                Log.e(TAG, "Camera pipeline start failed", error)
                stopPipeline()
                scheduleRecovery("start_failed")
            }
        }
        return generation
    }

    fun stop() {
        active = false
        pipelineGeneration.incrementAndGet()
        cameraHandler.post { stopPipeline() }
    }

    fun release() {
        active = false
        pipelineGeneration.incrementAndGet()
        cameraHandler.post {
            stopPipeline()
            cameraThread.quitSafely()
            codecThread.quitSafely()
        }
    }

    fun stats(): String {
        val elapsedSeconds = ((SystemClock.elapsedRealtime() - pipelineStartedMs.get()).coerceAtLeast(1)) / 1000.0
        val encoded = encodedFrames.get()
        val encoderFps = encoded / elapsedSeconds
        val dropped = (selectedConfig.fps * elapsedSeconds - encoded).toLong().coerceAtLeast(0)
        return "camera=${facingName(selectedFacing)} video=${selectedConfig.width}x${selectedConfig.height}@${selectedConfig.fps} encoder=${selectedConfig.encoder} encoded=$encoded encoderFps=${"%.2f".format(java.util.Locale.US, encoderFps)} dropped=$dropped yuv=${yuvFrames.get()} recoveries=${recoveryCount.get()} motion=${"%.2f".format(java.util.Locale.US, lastMotion.scorePercent)}% active=${lastMotion.motion} region=${lastMotion.region} motionMs=${"%.2f".format(java.util.Locale.US, lastMotion.processingMs)} ${eventManager.stats()} ${recorder.stats()}"
    }

    fun config(): VideoConfig = selectedConfig

    fun awaitRunning(config: VideoConfig, generation: Long, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (preparedGeneration == generation && selectedConfig == config && draining.get() && encodedFrames.get() > 0 && yuvFrames.get() > 0) return true
            try { Thread.sleep(100) } catch (_: InterruptedException) { return false }
        }
        return false
    }

    fun currentRecordingPath(): String? = recorder.currentPath()

    fun setMotionMasks(masks: List<MotionMask>) = motionDetector.setMasks(masks)
    fun setMotionSettings(settings: MotionSettings) {
        motionDetector.setThresholds(settings.pixelDelta, settings.scorePercent)
        eventManager.setTimings(settings.verifyMs, settings.quietMs)
    }
    fun setSystemEventSink(sink: ((String, String) -> Unit)?) { systemEventSink = sink }

    fun setFrameSink(wanted: (() -> Boolean)?, sink: ((CameraFrame) -> Unit)?) { frameWanted = wanted; frameSink = sink }

    fun recoverIfStalled(timeoutMs: Long): Boolean {
        if (!active || !draining.get()) return false
        val now = SystemClock.elapsedRealtime()
        val encodedStalled = now - lastEncodedFrameMs.get() > timeoutMs
        val yuvStalled = now - lastYuvFrameMs.get() > timeoutMs
        if (encodedStalled || yuvStalled) {
            scheduleRecovery("frame_stall(encoded=$encodedStalled,yuv=$yuvStalled)")
            return true
        }
        return false
    }

    private val cameraCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(device: CameraDevice) {
            camera = device
            val outputs = listOfNotNull(encoderSurface, imageReader?.surface)
            device.createCaptureSession(outputs, sessionCallback, cameraHandler)
        }

        override fun onDisconnected(device: CameraDevice) {
            Log.w(TAG, "Camera disconnected")
            val wasCurrent = camera === device
            if (wasCurrent) camera = null
            try { device.close() } catch (error: Throwable) { Log.e(TAG, "Failed to close disconnected camera", error) }
            if (wasCurrent) scheduleRecovery("disconnect")
        }

        override fun onError(device: CameraDevice, error: Int) {
            Log.e(TAG, "Camera error=$error")
            val wasCurrent = camera === device
            if (wasCurrent) camera = null
            try { device.close() } catch (closeError: Throwable) { Log.e(TAG, "Failed to close errored camera", closeError) }
            if (wasCurrent) scheduleRecovery("error_$error")
        }
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(captureSession: CameraCaptureSession) {
            val device = camera ?: return
            session = captureSession
            try {
                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                    addTarget(encoderSurface ?: return)
                    addTarget(imageReader?.surface ?: return)
                    set(android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(selectedConfig.fps, selectedConfig.fps))
                }.build()
                captureSession.setRepeatingRequest(request, null, cameraHandler)
                Log.i(TAG, "Camera pipeline active: $selectedConfig + matching YUV (motion <=320x240@5)")
            } catch (error: Throwable) {
                Log.e(TAG, "Capture session start failed", error)
            }
        }

        override fun onConfigureFailed(captureSession: CameraCaptureSession) {
            Log.e(TAG, "Capture session configuration failed")
            scheduleRecovery("configure_failed")
        }
    }

    private fun prepareEncoder(config: VideoConfig) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, config.width, config.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            val scaledBitRate = (800_000L * config.width * config.height * config.fps / (640L * 480 * 15))
                .coerceIn(400_000L, 12_000_000L).toInt()
            setInteger(MediaFormat.KEY_BIT_RATE, scaledBitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        codec = try {
            MediaCodec.createByCodecName(config.encoder)
        } catch (_: Throwable) {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        }.also {
            it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderSurface = it.createInputSurface()
            it.start()
        }
        encodedFrames.set(0)
        val now = SystemClock.elapsedRealtime()
        pipelineStartedMs.set(now)
        lastEncodedFrameMs.set(now)
        lastYuvFrameMs.set(now)
        draining.set(true)
        codecHandler.post(::drainEncoder)
    }

    private fun prepareImageReader(config: VideoConfig) {
        lastYuvAcceptedNs = 0
        yuvFrames.set(0)
        motionDetector.reset()
        eventManager.reset()
        imageReader = ImageReader.newInstance(config.width, config.height, ImageFormat.YUV_420_888, 3).apply {
            setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                image.use {
                    if (it.timestamp - lastYuvAcceptedNs >= 200_000_000L) {
                        lastYuvAcceptedNs = it.timestamp
                        val plane = it.planes[0]
                        val sample = motionDetector.process(plane.buffer, it.width, it.height, plane.rowStride, plane.pixelStride)
                        lastMotion = sample.result
                        eventManager.onMotion(sample.result, recorder.currentPath()) { saveColorJpeg(it) }
                        if (frameWanted?.invoke() == true) frameSink?.let { sink ->
                            sink(CameraFrame(
                                it.planes[0].buffer.duplicate(), it.planes[1].buffer.duplicate(), it.planes[2].buffer.duplicate(),
                                it.planes[0].rowStride, it.planes[1].rowStride, it.planes[2].rowStride,
                                it.planes[0].pixelStride, it.planes[1].pixelStride, it.planes[2].pixelStride,
                                it.width, it.height, it.timestamp
                            ))
                        }
                        yuvFrames.incrementAndGet()
                        lastYuvFrameMs.set(SystemClock.elapsedRealtime())
                    }
                }
            }, cameraHandler)
        }
    }

    private fun drainEncoder() {
        if (!draining.get()) return
        val activeCodec = codec ?: return
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val index = activeCodec.dequeueOutputBuffer(info, 0)
                if (index >= 0) {
                    if (info.size > 0) {
                        activeCodec.getOutputBuffer(index)?.let { recorder.write(it, info) }
                        encodedFrames.incrementAndGet()
                        lastEncodedFrameMs.set(SystemClock.elapsedRealtime())
                    }
                    activeCodec.releaseOutputBuffer(index, false)
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    Log.i(TAG, "AVC output format: ${activeCodec.outputFormat}")
                    recorder.onOutputFormatChanged(activeCodec.outputFormat)
                } else break
            }
        } catch (error: IllegalStateException) {
            if (draining.get()) Log.e(TAG, "Encoder drain failed", error)
        }
        if (draining.get()) codecHandler.postDelayed(::drainEncoder, 5)
    }

    private fun stopPipeline() {
        draining.set(false)
        eventManager.reset()
        recorder.stop()
        try { session?.stopRepeating() } catch (_: Throwable) {}
        try { session?.close() } catch (error: Throwable) { Log.e(TAG, "Session close failed", error) }
        session = null
        try { camera?.close() } catch (error: Throwable) { Log.e(TAG, "Camera close failed", error) }
        camera = null
        try { imageReader?.close() } catch (error: Throwable) { Log.e(TAG, "ImageReader close failed", error) }
        imageReader = null
        try { encoderSurface?.release() } catch (error: Throwable) { Log.e(TAG, "Encoder Surface release failed", error) }
        encoderSurface = null
        codec?.let {
            try { it.stop() } catch (error: Throwable) { Log.e(TAG, "Encoder stop failed", error) }
            try { it.release() } catch (error: Throwable) { Log.e(TAG, "Encoder release failed", error) }
        }
        codec = null
    }

    private fun scheduleRecovery(reason: String) {
        if (!active || !recoveryScheduled.compareAndSet(false, true)) return
        val failedGeneration = pipelineGeneration.get()
        Log.w(TAG, "Scheduling camera pipeline recovery after $reason")
        systemEventSink?.invoke("camera_recovery", reason)
        cameraHandler.post {
            stopPipeline()
            cameraHandler.postDelayed({
                recoveryScheduled.set(false)
                if (active && pipelineGeneration.get() == failedGeneration) {
                    recoveryCount.incrementAndGet()
                    Log.i(TAG, "Recovering camera pipeline attempt=${recoveryCount.get()}")
                    start(selectedConfig)
                }
            }, RECOVERY_DELAY_MS)
        }
    }

    private fun findCamera(facing: Int): String = cameraManager.cameraIdList.firstOrNull {
        cameraManager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == facing
    } ?: throw IllegalStateException("No ${facingName(facing)} camera")

    private fun facingName(facing: Int): String = if (facing == CameraCharacteristics.LENS_FACING_FRONT) "front" else "back"

    private fun copyPlane(buffer: java.nio.ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): ByteArray {
        val result = ByteArray(width * height)
        var target = 0
        for (y in 0 until height) for (x in 0 until width) result[target++] = buffer.get(y * rowStride + x * pixelStride)
        return result
    }

    private fun saveColorJpeg(image: android.media.Image): ByteArray {
        val width = image.width
        val height = image.height
        val y = copyPlane(image.planes[0].buffer, width, height, image.planes[0].rowStride, image.planes[0].pixelStride)
        val u = copyPlane(image.planes[1].buffer, width / 2, height / 2, image.planes[1].rowStride, image.planes[1].pixelStride)
        val v = copyPlane(image.planes[2].buffer, width / 2, height / 2, image.planes[2].rowStride, image.planes[2].pixelStride)
        val nv21 = ByteArray(width * height * 3 / 2)
        System.arraycopy(y, 0, nv21, 0, y.size)
        var p = y.size
        for (i in u.indices) { nv21[p++] = v[i]; nv21[p++] = u[i] }
        return ByteArrayOutputStream().use { out ->
            check(YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), 92, out))
            out.toByteArray()
        }
    }

    companion object {
        private const val TAG = "NexusHawk"
        private const val RECOVERY_DELAY_MS = 750L
    }
}
