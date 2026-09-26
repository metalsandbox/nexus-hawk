package com.example.nexushawk

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale

class SegmentedRecorder(
    context: Context,
    private val listener: Listener? = null,
    private val segmentDurationUs: Long = DEFAULT_SEGMENT_DURATION_US
) {
    interface Listener {
        fun onSegmentStarted(path: String, startedAtMs: Long)
        fun onSegmentCompleted(path: String, endedAtMs: Long, sizeBytes: Long)
    }
    private val recordingsRoot = File(context.getExternalFilesDir(null) ?: context.filesDir, "recordings")
    private var outputFormat: MediaFormat? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var segmentStartPtsUs = -1L
    private var segmentEndWallMs = -1L
    private var currentFile: File? = null
    private var completedSegments = 0L
    private var lastWrittenPtsUs = -1L

    @Synchronized
    fun onOutputFormatChanged(format: MediaFormat) {
        closeSegment()
        outputFormat = format
        Log.i(TAG, "Recorder received AVC format")
    }

    @Synchronized
    fun write(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) return
        val keyFrame = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0

        if (muxer == null) {
            if (!keyFrame) return
            openSegment(info.presentationTimeUs)
        } else if (keyFrame && System.currentTimeMillis() >= segmentEndWallMs) {
            closeSegment()
            openSegment(info.presentationTimeUs)
        }

        val activeMuxer = muxer ?: return
        val sample = buffer.duplicate().apply {
            position(info.offset)
            limit(info.offset + info.size)
        }
        val monotonicPtsUs = if (info.presentationTimeUs > lastWrittenPtsUs) {
            info.presentationTimeUs
        } else {
            lastWrittenPtsUs + TIMESTAMP_COLLISION_STEP_US
        }
        val sampleInfo = MediaCodec.BufferInfo().apply {
            set(0, info.size, monotonicPtsUs, info.flags)
        }
        try {
            activeMuxer.writeSampleData(trackIndex, sample, sampleInfo)
            lastWrittenPtsUs = monotonicPtsUs
        } catch (error: Throwable) {
            Log.e(TAG, "Failed writing recording sample", error)
            closeSegment()
        }
    }

    @Synchronized
    fun stop() {
        closeSegment()
        outputFormat = null
    }

    @Synchronized
    fun stats(): String = "segments=$completedSegments file=${currentFile?.name ?: "none"}"

    @Synchronized
    fun currentPath(): String? = currentFile?.absolutePath

    private fun openSegment(firstPtsUs: Long) {
        val format = outputFormat ?: return
        val nowMs = System.currentTimeMillis()
        val bucketStartMs = bucketStartMs(nowMs, segmentDurationUs / 1_000L)
        val bucketStart = Date(bucketStartMs)
        val dayDir = File(recordingsRoot, DAY_FORMAT.format(bucketStart)).apply { mkdirs() }
        var file = File(dayDir, "${TIME_FORMAT.format(bucketStart)}.mp4")
        var suffix = 1
        while (file.exists()) {
            file = File(dayDir, "${TIME_FORMAT.format(bucketStart)}-$suffix.mp4")
            suffix++
        }

        try {
            val newMuxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val newTrack = newMuxer.addTrack(format)
            newMuxer.start()
            muxer = newMuxer
            trackIndex = newTrack
            segmentStartPtsUs = firstPtsUs
            segmentEndWallMs = bucketStartMs + segmentDurationUs / 1_000L
            lastWrittenPtsUs = -1L
            currentFile = file
            listener?.onSegmentStarted(file.absolutePath, nowMs)
            Log.i(TAG, "Recording segment started: ${file.absolutePath}")
        } catch (error: Throwable) {
            Log.e(TAG, "Failed to start recording segment", error)
            muxer = null
            trackIndex = -1
            currentFile = null
        }
    }

    private fun closeSegment() {
        val closingMuxer = muxer ?: return
        val closingFile = currentFile
        muxer = null
        currentFile = null
        trackIndex = -1
        segmentStartPtsUs = -1L
        segmentEndWallMs = -1L
        lastWrittenPtsUs = -1L
        try {
            closingMuxer.stop()
            completedSegments++
            if (closingFile != null) listener?.onSegmentCompleted(closingFile.absolutePath, System.currentTimeMillis(), closingFile.length())
            Log.i(TAG, "Recording segment completed: ${closingFile?.absolutePath} (${closingFile?.length()} bytes)")
        } catch (error: Throwable) {
            Log.e(TAG, "Failed to finalize recording segment: ${closingFile?.absolutePath}", error)
        } finally {
            try { closingMuxer.release() } catch (_: Throwable) {}
        }
    }

    companion object {
        private const val TAG = "NexusHawk"
        private const val DEFAULT_SEGMENT_DURATION_US = 5L * 60L * 1_000_000L
        private const val TIMESTAMP_COLLISION_STEP_US = 1_000L
        private val DAY_FORMAT = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        private val TIME_FORMAT = SimpleDateFormat("HH-mm-ss", Locale.US)

        internal fun bucketStartMs(timestampMs: Long, durationMs: Long = DEFAULT_SEGMENT_DURATION_US / 1_000L): Long {
            require(durationMs > 0)
            val calendar = Calendar.getInstance().apply { timeInMillis = timestampMs }
            val elapsedTodayMs = ((calendar.get(Calendar.HOUR_OF_DAY) * 60L + calendar.get(Calendar.MINUTE)) * 60L + calendar.get(Calendar.SECOND)) * 1_000L + calendar.get(Calendar.MILLISECOND)
            return timestampMs - elapsedTodayMs % durationMs
        }
    }
}
