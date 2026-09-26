package com.example.nexushawk

import android.content.Context
import android.os.StatFs
import android.util.Log
import java.io.File

data class StorageGcResult(val deletedFiles: Int, val deletedBytes: Long, val usedBytes: Long, val freeBytes: Long) {
    override fun toString() = "storageGcDeleted=$deletedFiles storageGcBytes=$deletedBytes recordingBytes=$usedBytes"
}

class StorageGc(context: Context, private val store: EventStore) {
    private val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "recordings")
    @Synchronized
    fun run(currentPath: String?): StorageGcResult {
        store.pruneMissingMedia(currentPath)
        val files = root.walkTopDown().filter { it.isFile && it.extension.equals("mp4", true) }.toList()
        var used = files.sumOf { it.length() }
        var free = StatFs(root.absolutePath).availableBytes
        var deletedFiles = 0
        var deletedBytes = 0L
        val candidates = files.filter { it.absolutePath != currentPath }.sortedBy { it.lastModified() }
        for (file in candidates) {
            if (!RetentionPolicy.shouldDelete(used, free, MAX_RECORDING_BYTES, MIN_FREE_BYTES)) break
            val bytes = file.length()
            val path = file.absolutePath
            if (file.delete()) {
                store.deleteRecording(path)
                used -= bytes
                deletedBytes += bytes
                deletedFiles++
                free = StatFs(root.absolutePath).availableBytes
                Log.i(TAG, "Storage GC deleted $path ($bytes bytes)")
            } else Log.w(TAG, "Storage GC could not delete $path")
        }
        return StorageGcResult(deletedFiles, deletedBytes, used, free)
    }

    @Synchronized
    fun deleteInterrupted(): StorageGcResult {
        var deletedFiles = 0
        var deletedBytes = 0L
        store.interruptedRecordingPaths().forEach { path ->
            val file = File(path)
            val bytes = if (file.isFile) file.length() else 0L
            if (!file.exists() || file.delete()) {
                store.deleteRecording(path)
                deletedFiles++
                deletedBytes += bytes
            }
        }
        val used = root.walkTopDown().filter { it.isFile && it.extension.equals("mp4", true) }.sumOf { it.length() }
        return StorageGcResult(deletedFiles, deletedBytes, used, StatFs(root.absolutePath).availableBytes)
    }

    companion object {
        const val MAX_RECORDING_BYTES = 8L * 1024 * 1024 * 1024
        const val MIN_FREE_BYTES = 1500L * 1024 * 1024
        private const val TAG = "NexusHawk"
    }
}
