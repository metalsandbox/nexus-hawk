package com.example.nexushawk

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MotionEventState { IDLE, VERIFYING, ACTIVE, CLOSED }

class EventManager(
    context: Context,
    private val store: EventStore,
    verifyDurationMs: Long = 750,
    closeQuietDurationMs: Long = 10_000
) {
    @Volatile private var verifyDurationMs = verifyDurationMs
    @Volatile private var closeQuietDurationMs = closeQuietDurationMs
    private val snapshotsRoot = File(context.getExternalFilesDir(null) ?: context.filesDir, "events")
    private var state = MotionEventState.IDLE
    private var verifyingSinceMs = 0L
    private var quietSinceMs = 0L
    private var activeEventId: Long? = null
    private var maxScore = 0.0
    private var lastAssociatedRecording: String? = null

    init {
        store.closeInterruptedEvents(System.currentTimeMillis())
        store.closeInterruptedRecordings(System.currentTimeMillis())
    }

    @Synchronized
    fun onMotion(
        result: MotionResult,
        recordingPath: String?,
        snapshotJpeg: () -> ByteArray
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        when (state) {
            MotionEventState.IDLE -> if (result.motion) {
                state = MotionEventState.VERIFYING
                verifyingSinceMs = nowElapsed
                maxScore = result.scorePercent
            }
            MotionEventState.VERIFYING -> if (!result.motion) {
                resetToIdle()
            } else {
                maxScore = maxOf(maxScore, result.scorePercent)
                if (nowElapsed - verifyingSinceMs >= verifyDurationMs) {
                    val snapshot = saveSnapshot(snapshotJpeg, nowWall)
                    activeEventId = store.startEvent(nowWall, maxScore, snapshot?.absolutePath)
                    state = MotionEventState.ACTIVE
                    quietSinceMs = 0
                    associateRecording(recordingPath)
                    Log.i(TAG, "Motion event started: id=$activeEventId score=${"%.2f".format(Locale.US, maxScore)} snapshot=${snapshot?.name}")
                }
            }
            MotionEventState.ACTIVE -> {
                maxScore = maxOf(maxScore, result.scorePercent)
                activeEventId?.let { store.updateEventScore(it, maxScore) }
                associateRecording(recordingPath)
                if (result.motion) {
                    quietSinceMs = 0
                } else if (quietSinceMs == 0L) {
                    quietSinceMs = nowElapsed
                } else if (nowElapsed - quietSinceMs >= closeQuietDurationMs) {
                    val id = activeEventId
                    if (id != null) store.closeEvent(id, nowWall, maxScore)
                    state = MotionEventState.CLOSED
                    Log.i(TAG, "Motion event closed: id=$id score=${"%.2f".format(Locale.US, maxScore)}")
                }
            }
            MotionEventState.CLOSED -> resetToIdle()
        }
    }

    @Synchronized
    fun reset() {
        activeEventId?.let { store.closeEvent(it, System.currentTimeMillis(), maxScore) }
        resetToIdle()
    }

    @Synchronized fun setTimings(verifyMs: Long, quietMs: Long) {
        verifyDurationMs = verifyMs
        closeQuietDurationMs = quietMs
        reset()
    }

    @Synchronized
    fun stats(): String {
        val counts = store.eventCounts()
        return "eventState=$state eventId=${activeEventId ?: "none"} events=${counts.first} activeEvents=${counts.second}"
    }

    private fun associateRecording(path: String?) {
        val id = activeEventId ?: return
        if (path == null || path == lastAssociatedRecording) return
        store.associate(id, path)
        lastAssociatedRecording = path
    }

    private fun resetToIdle() {
        state = MotionEventState.IDLE
        verifyingSinceMs = 0
        quietSinceMs = 0
        activeEventId = null
        maxScore = 0.0
        lastAssociatedRecording = null
    }

    private fun saveSnapshot(snapshotJpeg: () -> ByteArray, timestampMs: Long): File? {
        val eventDir = File(snapshotsRoot, FORMAT.format(Date(timestampMs))).apply { mkdirs() }
        val file = File(eventDir, "original.jpg")
        return try {
            FileOutputStream(file).use { it.write(snapshotJpeg()) }
            file
        } catch (error: Throwable) {
            Log.e(TAG, "Failed saving motion snapshot", error)
            null
        }
    }

    companion object {
        private const val TAG = "NexusHawk"
        private val FORMAT = SimpleDateFormat("yyyy-MM-dd/HH-mm-ss-SSS", Locale.US)
    }
}
