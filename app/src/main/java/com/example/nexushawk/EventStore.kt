package com.example.nexushawk

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaExtractor

class EventStore(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, started_at_ms INTEGER NOT NULL, ended_at_ms INTEGER, state TEXT NOT NULL, max_motion_score REAL NOT NULL, snapshot_path TEXT)")
        db.execSQL("CREATE TABLE recordings (id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT NOT NULL UNIQUE, started_at_ms INTEGER NOT NULL, ended_at_ms INTEGER, size_bytes INTEGER NOT NULL DEFAULT 0, finalized INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE event_recordings (event_id INTEGER NOT NULL, recording_id INTEGER NOT NULL, PRIMARY KEY(event_id, recording_id))")
        db.execSQL("CREATE TABLE system_events (id INTEGER PRIMARY KEY AUTOINCREMENT, occurred_at_ms INTEGER NOT NULL, type TEXT NOT NULL, detail TEXT)")
        db.execSQL("CREATE INDEX idx_events_started ON events(started_at_ms)")
        db.execSQL("CREATE INDEX idx_recordings_started ON recordings(started_at_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE recordings ADD COLUMN finalized INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE recordings SET finalized = 1 WHERE ended_at_ms IS NOT NULL")
        }
        if (oldVersion < 3) {
            db.rawQuery("SELECT id,path FROM recordings WHERE ended_at_ms IS NOT NULL", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val playable = isPlayableMp4(cursor.getString(1))
                    db.execSQL("UPDATE recordings SET finalized = ? WHERE id = ?", arrayOf<Any>(if (playable) 1 else 0, id))
                }
            }
        }
    }

    @Synchronized
    fun closeInterruptedEvents(endedAtMs: Long) {
        writableDatabase.update("events", ContentValues().apply {
            put("ended_at_ms", endedAtMs)
            put("state", "CLOSED")
        }, "state = 'ACTIVE'", null)
    }

    @Synchronized
    fun closeInterruptedRecordings(endedAtMs: Long) {
        val open = readableDatabase.rawQuery("SELECT id,path FROM recordings WHERE ended_at_ms IS NULL", null).use { cursor ->
            val rows = mutableListOf<Pair<Long, String>>()
            while (cursor.moveToNext()) rows += cursor.getLong(0) to cursor.getString(1)
            rows
        }
        open.forEach { (id, path) ->
            writableDatabase.update("recordings", ContentValues().apply {
                put("ended_at_ms", endedAtMs)
                put("size_bytes", java.io.File(path).takeIf { it.isFile }?.length() ?: 0L)
            }, "id = ?", arrayOf(id.toString()))
        }
    }

    @Synchronized
    fun startEvent(startedAtMs: Long, score: Double, snapshotPath: String?): Long = writableDatabase.insertOrThrow(
        "events", null, ContentValues().apply {
            put("started_at_ms", startedAtMs)
            put("state", "ACTIVE")
            put("max_motion_score", score)
            put("snapshot_path", snapshotPath)
        })

    @Synchronized
    fun updateEventScore(eventId: Long, score: Double) {
        writableDatabase.execSQL(
            "UPDATE events SET max_motion_score = MAX(max_motion_score, ?) WHERE id = ?",
            arrayOf<Any>(score, eventId)
        )
    }

    @Synchronized
    fun closeEvent(eventId: Long, endedAtMs: Long, score: Double) {
        writableDatabase.update("events", ContentValues().apply {
            put("ended_at_ms", endedAtMs)
            put("state", "CLOSED")
            put("max_motion_score", score)
        }, "id = ?", arrayOf(eventId.toString()))
    }

    @Synchronized
    fun startRecording(path: String, startedAtMs: Long): Long {
        writableDatabase.insertWithOnConflict("recordings", null, ContentValues().apply {
            put("path", path)
            put("started_at_ms", startedAtMs)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        return recordingId(path) ?: error("Recording row missing for $path")
    }

    @Synchronized
    fun closeRecording(path: String, endedAtMs: Long, sizeBytes: Long) {
        writableDatabase.update("recordings", ContentValues().apply {
            put("ended_at_ms", endedAtMs)
            put("size_bytes", sizeBytes)
            put("finalized", 1)
        }, "path = ?", arrayOf(path))
    }

    @Synchronized
    fun associate(eventId: Long, recordingPath: String) {
        val recordingId = recordingId(recordingPath) ?: return
        writableDatabase.insertWithOnConflict("event_recordings", null, ContentValues().apply {
            put("event_id", eventId)
            put("recording_id", recordingId)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    @Synchronized
    fun deleteRecording(path: String) {
        val id = recordingId(path) ?: return
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("event_recordings", "recording_id = ?", arrayOf(id.toString()))
            writableDatabase.delete("recordings", "id = ?", arrayOf(id.toString()))
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
    }

    @Synchronized
    fun logSystemEvent(type: String, detail: String) {
        writableDatabase.insert("system_events", null, ContentValues().apply {
            put("occurred_at_ms", System.currentTimeMillis()); put("type", type); put("detail", detail)
        })
    }

    @Synchronized
    fun eventCounts(): Pair<Long, Long> {
        val db = readableDatabase
        val total = db.rawQuery("SELECT COUNT(*) FROM events", null).use { it.moveToFirst(); it.getLong(0) }
        val active = db.rawQuery("SELECT COUNT(*) FROM events WHERE state = 'ACTIVE'", null).use { it.moveToFirst(); it.getLong(0) }
        return total to active
    }

    @Synchronized
    fun eventsJson(fromMs: Long? = null, toMs: Long? = null, limit: Int = 48, offset: Int = 0): String = readableDatabase.rawQuery(
        "SELECT id,started_at_ms,ended_at_ms,state,max_motion_score,snapshot_path FROM events WHERE started_at_ms >= ? AND started_at_ms < ? ORDER BY started_at_ms DESC LIMIT ? OFFSET ?",
        arrayOf((fromMs ?: 0L).toString(), (toMs ?: Long.MAX_VALUE).toString(), limit.coerceIn(1, 100).toString(), offset.coerceAtLeast(0).toString())
    ).use { cursor ->
        val rows = mutableListOf<String>()
        while (cursor.moveToNext()) rows += """{"id":${cursor.getLong(0)},"startedAt":${cursor.getLong(1)},"endedAt":${if (cursor.isNull(2)) "null" else cursor.getLong(2)},"state":"${cursor.getString(3)}","score":${cursor.getDouble(4)},"snapshotUrl":${if (cursor.isNull(5)) "null" else "\"/media/event/${cursor.getLong(0)}\""}}"""
        rows.joinToString(prefix = "[", postfix = "]")
    }

    @Synchronized
    fun recordingsJson(fromMs: Long? = null, toMs: Long? = null, limit: Int = 48, offset: Int = 0): String = readableDatabase.rawQuery(
        "SELECT id,path,started_at_ms,ended_at_ms,size_bytes,finalized FROM recordings WHERE started_at_ms >= ? AND started_at_ms < ? ORDER BY started_at_ms DESC LIMIT ? OFFSET ?",
        arrayOf((fromMs ?: 0L).toString(), (toMs ?: Long.MAX_VALUE).toString(), limit.coerceIn(1, 100).toString(), offset.coerceAtLeast(0).toString())
    ).use { cursor ->
        val rows = mutableListOf<String>()
        while (cursor.moveToNext()) rows += """{"id":${cursor.getLong(0)},"name":"${jsonEscape(java.io.File(cursor.getString(1)).name)}","startedAt":${cursor.getLong(2)},"endedAt":${if (cursor.isNull(3)) "null" else cursor.getLong(3)},"sizeBytes":${cursor.getLong(4)},"playable":${cursor.getInt(5) == 1},"mediaUrl":"/media/recording/${cursor.getLong(0)}","thumbnailUrl":"/media/recording-thumbnail/${cursor.getLong(0)}"}"""
        rows.joinToString(prefix = "[", postfix = "]")
    }

    @Synchronized
    fun mediaRangeJson(): String = readableDatabase.rawQuery(
        "SELECT MIN(started_at_ms), MAX(COALESCE(ended_at_ms, started_at_ms)), COUNT(*) FROM recordings", null
    ).use { cursor ->
        cursor.moveToFirst()
        """{"oldestAt":${if (cursor.isNull(0)) "null" else cursor.getLong(0)},"newestAt":${if (cursor.isNull(1)) "null" else cursor.getLong(1)},"count":${cursor.getLong(2)}}"""
    }

    @Synchronized
    fun deleteEventsBefore(cutoffMs: Long): Int {
        val rows = readableDatabase.rawQuery("SELECT id,snapshot_path FROM events WHERE started_at_ms < ? AND state != 'ACTIVE'", arrayOf(cutoffMs.toString())).use { cursor ->
            val result = mutableListOf<Pair<Long, String?>>()
            while (cursor.moveToNext()) result += cursor.getLong(0) to if (cursor.isNull(1)) null else cursor.getString(1)
            result
        }
        if (rows.isEmpty()) return 0
        writableDatabase.beginTransaction()
        try {
            rows.forEach { (id, path) ->
                path?.let { java.io.File(it).delete() }
                writableDatabase.delete("event_recordings", "event_id = ?", arrayOf(id.toString()))
                writableDatabase.delete("events", "id = ?", arrayOf(id.toString()))
            }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
        return rows.size
    }

    @Synchronized
    fun interruptedRecordingPaths(): List<String> = readableDatabase.rawQuery(
        "SELECT path FROM recordings WHERE ended_at_ms IS NOT NULL AND finalized = 0", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    @Synchronized
    fun pruneMissingMedia(currentRecordingPath: String?): Pair<Int, Int> {
        val missingRecordings = readableDatabase.rawQuery("SELECT id,path FROM recordings", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val path = cursor.getString(1)
                    if (path != currentRecordingPath && !java.io.File(path).isFile) add(cursor.getLong(0))
                }
            }
        }
        val missingSnapshots = readableDatabase.rawQuery("SELECT id,snapshot_path FROM events WHERE snapshot_path IS NOT NULL", null).use { cursor ->
            buildList { while (cursor.moveToNext()) if (!java.io.File(cursor.getString(1)).isFile) add(cursor.getLong(0)) }
        }
        if (missingRecordings.isEmpty() && missingSnapshots.isEmpty()) return 0 to 0
        writableDatabase.beginTransaction()
        try {
            missingRecordings.forEach { id ->
                writableDatabase.delete("event_recordings", "recording_id = ?", arrayOf(id.toString()))
                writableDatabase.delete("recordings", "id = ?", arrayOf(id.toString()))
            }
            missingSnapshots.forEach { id -> writableDatabase.execSQL("UPDATE events SET snapshot_path = NULL WHERE id = ?", arrayOf(id)) }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
        return missingRecordings.size to missingSnapshots.size
    }

    @Synchronized
    fun eventSnapshot(eventId: Long): String? = readableDatabase.rawQuery(
        "SELECT snapshot_path FROM events WHERE id = ?", arrayOf(eventId.toString())
    ).use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }

    @Synchronized
    fun recordingPath(recordingId: Long): String? = readableDatabase.rawQuery(
        "SELECT path FROM recordings WHERE id = ?", arrayOf(recordingId.toString())
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun recordingId(path: String): Long? = readableDatabase.rawQuery(
        "SELECT id FROM recordings WHERE path = ?", arrayOf(path)
    ).use { if (it.moveToFirst()) it.getLong(0) else null }

    private fun jsonEscape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun isPlayableMp4(path: String): Boolean = try {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            extractor.trackCount > 0
        } finally { extractor.release() }
    } catch (_: Throwable) { false }

    companion object {
        private const val DATABASE_NAME = "nexus_hawk.db"
        private const val DATABASE_VERSION = 3
    }
}
