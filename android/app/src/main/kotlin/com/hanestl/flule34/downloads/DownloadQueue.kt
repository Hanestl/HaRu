package com.hanestl.flule34.downloads

import androidx.core.net.toUri
import androidx.work.*
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.Video
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

internal const val TREE = "downloads.tree"
internal const val WIFI = "flule34.settings.wifi_only_downloads"
internal const val LIMIT = "flule34.settings.download_concurrent_tasks"
internal val HaruApp.wifiOnly get() = prefs.getBoolean(WIFI, false)
internal val HaruApp.parallelism: Int
    get() = (try {
        prefs.getString(LIMIT, null)?.toIntOrNull() ?: 2
    } catch (_: ClassCastException) {
        runCatching { prefs.getInt(LIMIT, 2) }.getOrDefault(2)
    }).coerceIn(1, 4)
internal val HaruApp.downloadTree get() = prefs.getString(TREE, null)

private fun taskId() = TASK_PREFIX + UUID.randomUUID()

// Only a pinned local document is verification-only. An explicit new copy clears
// the path before scheduling, and other SAF providers may need network access.
private fun Download.isLocalDocumentCheck(): Boolean {
    if (!hasUnverifiedDocument) return false
    val uri = path.toUri()
    if (uri.authority != "com.android.externalstorage.documents" &&
        uri.authority != "com.android.providers.downloads.documents") return false
    val parts = uri.pathSegments
    return parts.size == 4 && parts[0] == "tree" && parts[2] == "document"
}

private suspend fun HaruApp.schedule(id: String, task: String) {
    val row = findDownload(id) ?: return
    if (row.task != task || !row.active) return
    val network = when {
        row.isLocalDocumentCheck() -> NetworkType.NOT_REQUIRED
        wifiOnly -> NetworkType.UNMETERED
        else -> NetworkType.CONNECTED
    }
    val request = OneTimeWorkRequestBuilder<DownloadWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
        .setInputData(workDataOf("record" to id, "task" to task, "tree" to downloadTree))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(this).enqueueUniqueWork(task, ExistingWorkPolicy.KEEP, request).await()
}

internal typealias ScheduleDownload = suspend (id: String, task: String) -> Unit

private suspend fun HaruApp.submit(id: String, task: String, schedule: ScheduleDownload) {
    try {
        schedule(id, task)
    } catch (e: Exception) {
        // A restored request might already have a worker finishing its file. Never
        // overwrite that result or fail a newer generation.
        downloadFiles.withLock(id) {
            val current = findDownload(id)
            if (current != null && current.task == task && current.active) {
                updateDownload(current) { put("state", "failed"); put("error_message", "interrupted") }
            }
        }
        throw e
    }
}

// Leave waiting for a record cancellable. Once its write begins, finish the WorkManager
// handoff (or persist an error) even if the originating screen has already left.
private suspend fun HaruApp.commitAndSchedule(
    id: String, schedule: ScheduleDownload, persist: suspend (String) -> Boolean,
): Boolean {
    currentCoroutineContext().ensureActive()
    return withContext(NonCancellable) {
        val task = taskId()
        if (!persist(task)) return@withContext false
        submit(id, task, schedule)
        true
    }
}

internal suspend fun HaruApp.enqueue(
    video: Video, quality: String, schedule: ScheduleDownload = this::schedule,
): Boolean = withContext(Dispatchers.IO) {
    val q = quality.trim()
    val id = video.recordId(q)
    downloadActions.withLock(id) {
        val current = findDownload(id)
        when {
            current == null -> commitAndSchedule(id, schedule) { insertDownload(video, q, id, it) }
            current.state == "canceled" -> restartLocked(current, schedule)
            else -> false
        }
    }
}

private suspend fun HaruApp.restartLocked(row: Download, schedule: ScheduleDownload, newCopy: Boolean = false): Boolean =
    commitAndSchedule(row.id, schedule) { token ->
        updateDownload(row) {
            put("task_id", token); put("state", "queued"); putNull("error_message")
            if (newCopy) putNull("file_path") // Keep the validated private source for republication.
            if (!row.task.startsWith(TASK_PREFIX) || row.complete) {
                putNull("file_path"); putNull("completed_at"); putNull("total_bytes"); put("bytes_downloaded", 0L)
            }
        }
    }

internal suspend fun HaruApp.restart(
    row: Download, confirmUnavailable: Boolean = false, schedule: ScheduleDownload = this::schedule,
) = withContext(Dispatchers.IO) {
    downloadActions.withLock(row.id) {
        val current = findDownload(row.id) ?: return@withLock false
        if (current.task != row.task || current.active || (confirmUnavailable && current != row)) return@withLock false
        val status = if (current.complete && current.path.isNotBlank()) fileStatus(current) else null
        current.canRetry(status, confirmUnavailable) && restartLocked(current, schedule,
            newCopy = confirmUnavailable && current.hasUnverifiedDocument)
    }
}

// Retire under the publication lock before cancelling work or waiting for a transfer.
// A restart at either boundary must see a paused record and reject the old worker.
private suspend fun HaruApp.retireAndStop(
    row: Download, onChanged: (String) -> Unit = downloadChanges::changed,
): String? {
    val retired = taskId()
    val changed = downloadPublications.withLock(row.id) {
        updateDownload(row, activeOnly = true, onChanged = onChanged) {
            put("task_id", retired); put("state", "paused"); putNull("error_message")
        }
    }
    if (!changed) return null
    if (row.task.startsWith(TASK_PREFIX)) {
        WorkManager.getInstance(this).cancelUniqueWork(row.task).await()
    }
    return retired
}

internal suspend fun HaruApp.pause(row: Download) = withContext(Dispatchers.IO + NonCancellable) {
    downloadActions.withLock(row.id) {
        val retired = retireAndStop(row) ?: return@withLock
        downloadFiles.withLock(row.id) locked@{
            val current = findDownload(row.id) ?: return@locked
            if (current.task != retired || current.state != "paused") return@locked
            val bytes = partial(current).length()
            if (bytes != current.bytes) updateDownload(current) { put("bytes_downloaded", bytes) }
        }
    }
    DownloadDestinations.prune(this@pause)
}

internal enum class DeleteMode { RECORDS, INVALID, FILES }

internal suspend fun HaruApp.removeDownloads(rows: List<Download>, mode: DeleteMode): RemovalResult =
    withContext(Dispatchers.IO + NonCancellable) {
        val result = removeRows(rows, mode)
        DownloadDestinations.prune(this@removeDownloads)
        result
    }

private suspend fun HaruApp.removeRows(rows: List<Download>, mode: DeleteMode): RemovalResult =
    downloadChanges.batch { onChanged ->
        var matched = if (mode == DeleteMode.INVALID) 0 else rows.size
        var deleted = 0
        for (row in rows) {
            if (mode == DeleteMode.INVALID && !row.complete) continue
            try {
                downloadActions.withLock(row.id) {
                    val token = if (mode != DeleteMode.INVALID && row.active && row.task.startsWith(TASK_PREFIX)) {
                        retireAndStop(row, onChanged) ?: row.task
                    } else row.task
                    downloadFiles.withLock(row.id) locked@{
                        val current = findDownload(row.id) ?: return@locked
                        if (current.task != token || current.active && current.task.startsWith(TASK_PREFIX)) return@locked
                        if (mode == DeleteMode.INVALID &&
                            (current != row || !current.complete || fileStatus(current) != DownloadFileStatus.INVALID)) return@locked
                        if (mode == DeleteMode.INVALID) matched++
                        if (mode == DeleteMode.FILES && (row.complete || current.complete)) {
                            if (!current.canDeleteFile(row) || !validFile(current)) return@locked
                            if (!removeFile(current.path)) return@locked
                        }
                        if (!current.complete && current.task.startsWith(TASK_PREFIX) && current.path.isNotBlank() &&
                            ownedPending(current.path.toUri(), current) && !removeFile(current.path)) return@locked
                        if (!cleanLegacyStage(current)) return@locked
                        if (deleteDownload(current, onChanged)) {
                            clearPartial(current)
                            deleted++
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Downloads", "Removal failed: ${e.javaClass.simpleName}")
            }
        }
        RemovalResult(matched, deleted)
    }

internal suspend fun HaruApp.reconcileLegacyDownload(row: Download) {
    val state = row.legacyRecovery { validFile(it) } ?: return
    updateDownload(row) {
        put("state", state)
        putNull("error_message")
        if (state == "complete") {
            put("bytes_downloaded", row.total)
            put("completed_at", System.currentTimeMillis() / 1000)
        }
    }
}

internal suspend fun restoreDownloads(app: HaruApp) = withContext(Dispatchers.IO) {
    val pending = try {
        app.downloads(activeOnly = true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("Downloads", "Restore failed: ${e.javaClass.simpleName}")
        return@withContext
    }
    for (row in pending) {
        try {
            downloadActions.withLock(row.id) {
                val current = app.findDownload(row.id) ?: return@withLock
                if (!current.active || current.task != row.task) return@withLock
                if (current.task.startsWith(TASK_PREFIX)) {
                    // KEEP repairs process death between committing a generation and scheduling it.
                    withContext(NonCancellable) { app.submit(current.id, current.task, app::schedule) }
                } else {
                    app.reconcileLegacyDownload(current)
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            android.util.Log.w("Downloads", "Restore failed: ${e.javaClass.simpleName}")
        }
    }
    DownloadDestinations.prune(app)
}
