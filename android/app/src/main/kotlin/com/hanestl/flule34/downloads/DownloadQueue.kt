package com.hanestl.flule34.downloads

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.work.*
import com.hanestl.flule34.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TABLE = "download_records"
internal const val TREE = "downloads.tree"
internal const val WIFI = "flule34.settings.wifi_only_downloads"
internal const val LIMIT = "flule34.settings.download_concurrent_tasks"
internal val HaruApp.wifiOnly get() = prefs.getBoolean(WIFI, false)
internal val HaruApp.parallelism get() = (prefs.all[LIMIT]?.toString()?.toIntOrNull() ?: 2).coerceIn(1, 4)
internal val HaruApp.downloadTree get() = prefs.getString(TREE, null)
internal val changes = MutableStateFlow(0L)
private val actions = Mutex()
private val fileLocks = Array(64) { Mutex() }
internal val Download.fileLock get() = fileLocks[id.hashCode() and 63]
private fun changed() = changes.update { it + 1 }
private fun now() = System.currentTimeMillis() / 1000
private fun taskId() = TASK_PREFIX + UUID.randomUUID()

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

// The task token is also a generation guard against late writes from a cancelled worker.
internal suspend fun HaruApp.updateDownload(row: Download, block: ContentValues.() -> Unit): Boolean {
    val values = ContentValues().apply { put("updated_at", now()); block() }
    val updated = store.withDb { db ->
        db.update(TABLE, values, "id=? AND user_id=? AND COALESCE(task_id,'')=?",
            arrayOf(row.id, OWNER, row.task)) == 1
    }
    if (updated) changed()
    return updated
}

private fun HaruApp.schedule(row: Download) {
    val network = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
    val request = OneTimeWorkRequestBuilder<DownloadWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
        .setInputData(workDataOf("record" to row.id, "task" to row.task, "tree" to downloadTree))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(this).enqueueUniqueWork(row.task, ExistingWorkPolicy.KEEP, request).result.get()
}

private suspend fun HaruApp.submit(row: Download) {
    try {
        schedule(row)
    } catch (e: Exception) {
        updateDownload(row) { put("state", "failed"); put("error_message", "interrupted") }
        throw e
    }
}

internal suspend fun HaruApp.enqueue(video: Video, quality: String): Boolean = withContext(Dispatchers.IO) {
    actions.withLock {
        val q = quality.trim()
        val record = video.recordId(q)
        val exists = findDownload(record)
        if (exists?.state == "canceled") return@withLock restartLocked(exists)
        if (exists != null) return@withLock false
        val token = taskId()
        val inserted = store.transaction { db ->
            db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id, created_at, last_authenticated_at) VALUES(?,?,?)",
                arrayOf<Any>(OWNER, now(), now()))
            db.insertWithOnConflict(TABLE, null, ContentValues().apply {
                put("id", record); put("task_id", token); put("user_id", OWNER)
                put("video_id", video.storageKey); put("title", video.title); put("thumbnail_url", video.thumbnail)
                put("file_name", video.filename(q)); put("quality", q); put("state", "queued")
                put("bytes_downloaded", 0L); put("created_at", now()); put("updated_at", now())
            }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        }
        if (inserted) {
            changed()
            submit(checkNotNull(findDownload(record)))
        }
        inserted
    }
}

private suspend fun HaruApp.restartLocked(row: Download): Boolean {
    val token = taskId()
    if (!updateDownload(row) {
        put("task_id", token); put("state", "queued"); putNull("error_message")
        if (!row.task.startsWith(TASK_PREFIX) || row.complete) {
            putNull("file_path"); putNull("completed_at"); putNull("total_bytes"); put("bytes_downloaded", 0L)
        }
    }) return false
    submit(row.copy(task = token))
    return true
}

internal suspend fun HaruApp.restart(row: Download, confirmUnavailable: Boolean = false) = withContext(Dispatchers.IO) {
    actions.withLock {
        val current = findDownload(row.id) ?: return@withLock false
        if (current.task != row.task || (confirmUnavailable && current != row)) return@withLock false
        val status = if (current.complete && current.path.isNotBlank()) fileStatus(current) else null
        current.canRetry(status, confirmUnavailable) && restartLocked(current)
    }
}

private fun HaruApp.stop(row: Download) {
    if (row.task.startsWith(TASK_PREFIX)) WorkManager.getInstance(this).cancelUniqueWork(row.task)
}

internal suspend fun HaruApp.pause(row: Download) = withContext(Dispatchers.IO + NonCancellable) {
    actions.withLock {
        stop(row)
        row.fileLock.withLock locked@{
            val current = findDownload(row.id) ?: return@locked
            if (current.task == row.task && current.active) updateDownload(current) {
                put("task_id", taskId()); put("state", "paused"); put("bytes_downloaded", partial(current).length())
            }
        }
    }
}

internal enum class DeleteMode { RECORDS, INVALID, FILES }

internal suspend fun HaruApp.removeDownloads(rows: List<Download>, mode: DeleteMode): RemovalResult =
    withContext(Dispatchers.IO + NonCancellable) {
        actions.withLock {
            // Invalid-only cleanup matches a record only after checking its current file under lock.
            var matched = if (mode == DeleteMode.INVALID) 0 else rows.size
            var deleted = 0
            for (row in rows) {
                if (mode == DeleteMode.INVALID && !row.complete) continue
                if (row.active && mode != DeleteMode.INVALID) stop(row)
                row.fileLock.withLock locked@{
                    val current = findDownload(row.id) ?: return@locked
                    if (current.task != row.task) return@locked
                    if (mode == DeleteMode.INVALID &&
                        (current != row || !current.complete || fileStatus(current) != DownloadFileStatus.INVALID)) return@locked
                    if (mode == DeleteMode.INVALID) matched++
                    if (mode == DeleteMode.FILES && (row.complete || current.complete)) {
                        if (!current.canDeleteFile(row) || !validFile(current)) return@locked
                        if (!removeFile(current.path)) return@locked
                    }
                    val count = store.withDb { db ->
                        db.delete(TABLE, "user_id=? AND id=?", arrayOf(OWNER, current.id))
                    }
                    if (count > 0) {
                        clearPartial(current)
                        deleted++
                        changed()
                    }
                }
            }
            RemovalResult(matched, deleted)
        }
    }

internal suspend fun HaruApp.reconcileLegacyDownload(row: Download) {
    val state = row.legacyRecovery { validFile(it) } ?: return
    updateDownload(row) {
        put("state", state)
        putNull("error_message")
        if (state == "complete") {
            put("bytes_downloaded", row.total)
            put("completed_at", now())
        }
    }
}

internal suspend fun restoreDownloads(app: HaruApp) = withContext(Dispatchers.IO) {
    runCatching {
        actions.withLock {
            for (row in app.downloads(activeOnly = true)) {
                if (row.task.startsWith(TASK_PREFIX)) {
                    // KEEP also repairs a process death after committing the row but before enqueue.
                    runCatching { app.submit(row) }
                } else {
                    app.reconcileLegacyDownload(row)
                }
            }
        }
    }.onFailure { android.util.Log.w("Downloads", "Restore failed: ${it.javaClass.simpleName}") }
    Unit
}
