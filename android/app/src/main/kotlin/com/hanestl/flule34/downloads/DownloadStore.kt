package com.hanestl.flule34.downloads

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.Video
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

private const val TABLE = "download_records"
private fun now() = System.currentTimeMillis() / 1000

internal data class DownloadProgress(val bytes: Long, val total: Long)

// Progress is transient and keyed by generation. Only structural changes invalidate
// the ordered list; the database remains authoritative after process recreation.
internal class DownloadChanges {
    val records = MutableStateFlow(0L)
    val progress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())

    private fun clearProgress(task: String) {
        progress.update { if (task in it) it - task else it }
    }

    fun changed(task: String) {
        clearProgress(task)
        records.update { it + 1 }
    }

    // Only writes made through this callback join the batch. Other callers still notify immediately.
    suspend fun <T> batch(block: suspend (onChanged: (String) -> Unit) -> T): T {
        var dirty = false
        try {
            return block { task ->
                dirty = true
                clearProgress(task)
            }
        } finally {
            if (dirty) records.update { it + 1 }
        }
    }

    fun progressed(task: String, bytes: Long, total: Long) {
        progress.update { it + (task to DownloadProgress(bytes, total)) }
    }
}

internal val downloadChanges = DownloadChanges()

private fun Cursor.download(): Download {
    fun text(key: String) = getString(getColumnIndexOrThrow(key)).orEmpty()
    fun size(key: String) = getLong(getColumnIndexOrThrow(key))
    return Download(
        text("id"), text("task_id"), restoreVideo(text("video_id"), text("title"), text("thumbnail_url")),
        text("quality"), text("file_name"), text("state"), size("bytes_downloaded"), size("total_bytes"),
        text("file_path"), text("error_message")
    )
}

internal suspend fun HaruApp.downloads(activeOnly: Boolean = false): List<Download> =
    store.withDb { db -> db.readDownloads(activeOnly) }

internal fun SQLiteDatabase.readDownloads(activeOnly: Boolean): List<Download> {
    val selection = if (activeOnly) {
        "user_id=? AND state IN (${activeDownloadStates.joinToString { "?" }})"
    } else "user_id=?"
    val args = if (activeOnly) arrayOf(OWNER) + activeDownloadStates else arrayOf(OWNER)
    return query(TABLE, null, selection, args, null, null, "created_at DESC, id DESC").use { c ->
        buildList { while (c.moveToNext()) add(c.download()) }
    }
}

internal suspend fun HaruApp.findDownload(id: String): Download? = store.withDb { db ->
    db.query(TABLE, null, "user_id=? AND id=?", arrayOf(OWNER, id), null, null, null).use { c ->
        if (c.moveToFirst()) c.download() else null
    }
}

internal suspend fun HaruApp.insertDownload(video: Video, quality: String, id: String, token: String): Boolean {
    val inserted = store.transaction { db ->
        db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id, created_at, last_authenticated_at) VALUES(?,?,?)",
            arrayOf<Any>(OWNER, now(), now()))
        db.insertWithOnConflict(TABLE, null, ContentValues().apply {
            put("id", id); put("task_id", token); put("user_id", OWNER)
            put("video_id", video.storageKey); put("title", video.title); put("thumbnail_url", video.thumbnail)
            put("file_name", video.filename(quality)); put("quality", quality); put("state", "queued")
            put("bytes_downloaded", 0L); put("created_at", now()); put("updated_at", now())
        }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }
    if (inserted) downloadChanges.changed(token)
    return inserted
}

private suspend fun HaruApp.writeDownload(
    row: Download, values: ContentValues, activeOnly: Boolean = false,
): Boolean = store.withDb { db ->
    // A cancelled or replaced worker must not publish even a progress tick to a new generation.
    val states = if (activeOnly) activeDownloadStates else emptySet()
    val guard = if (activeOnly) " AND state IN (${states.joinToString { "?" }})" else ""
    db.update(TABLE, values, "id=? AND user_id=? AND COALESCE(task_id,'')=?$guard",
        arrayOf(row.id, OWNER, row.task) + states) == 1
}

internal suspend fun HaruApp.updateDownload(
    row: Download, activeOnly: Boolean = false, onChanged: (String) -> Unit = downloadChanges::changed,
    block: ContentValues.() -> Unit,
): Boolean {
    val updated = writeDownload(row, ContentValues().apply { put("updated_at", now()); block() }, activeOnly)
    if (updated) onChanged(row.task)
    return updated
}

// Retiring a generation must not clear its progress between a successful write and its tick.
internal suspend fun HaruApp.updateProgress(row: Download, bytes: Long, total: Long): Boolean =
    downloadPublications.withLock(row.id) {
        val updated = writeDownload(row, ContentValues().apply {
            put("updated_at", now()); put("bytes_downloaded", bytes); put("total_bytes", total)
        })
        if (updated) downloadChanges.progressed(row.task, bytes, total)
        updated
    }

internal suspend fun HaruApp.deleteDownload(
    row: Download, onChanged: (String) -> Unit = downloadChanges::changed,
): Boolean {
    val deleted = store.withDb { db ->
        db.delete(TABLE, "id=? AND user_id=? AND COALESCE(task_id,'')=?", arrayOf(row.id, OWNER, row.task)) == 1
    }
    if (deleted) onChanged(row.task)
    return deleted
}
