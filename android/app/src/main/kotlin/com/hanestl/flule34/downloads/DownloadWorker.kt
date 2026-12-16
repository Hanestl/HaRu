package com.hanestl.flule34.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import java.io.IOException
import kotlinx.coroutines.*

private const val GROUP = "flule34-background-tasks"

// Waiting for a transfer slot must not count as a WorkManager retry.
internal class DownloadSlots(private val limit: () -> Int) {
    private val waiting = ArrayDeque<CompletableDeferred<Unit>>()
    private var active = 0

    @Synchronized fun drain() {
        while (waiting.isNotEmpty() && active < limit()) {
            active++
            waiting.removeFirst().complete(Unit)
        }
    }

    suspend fun <T> withSlot(block: suspend () -> T): T {
        val ticket = CompletableDeferred<Unit>()
        synchronized(this) { waiting.addLast(ticket) }
        try {
            drain()
            ticket.await()
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            synchronized(this) {
                // A cancelled waiter may already have been granted its slot.
                if (!waiting.remove(ticket)) active--
                drain()
            }
        }
    }
}

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = applicationContext as HaruApp
    private val notificationId = 20000 + (id.hashCode() and 0x3fffffff)
    private val tree get() = inputData.getString("tree")

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val record = inputData.getString("record") ?: return@withContext Result.failure()
        val token = inputData.getString("task") ?: return@withContext Result.failure()
        val first = app.findDownload(record) ?: return@withContext Result.success()
        if (!first.active || first.task != token) return@withContext Result.success()
        app.downloadSlots.withSlot {
            downloadFiles.withLock(record) {
                val row = app.findDownload(record)
                if (row == null || row.task != token || !row.active) Result.success()
                else perform(row).also { DownloadDestinations.prune(app) }
            }
        }
    }

    private suspend fun perform(row: Download): Result {
        var saving = row.path.isNotBlank()
        try {
            setForeground(notification(null))
            // Recovery can also involve a long sequential read from a remote provider.
            // Recheck the original tree even if the user changed their default directory.
            val previous = if (row.hasUnverifiedDocument) documentTree(row.path) else tree
            if (app.recoverPublished(row, previous)) return Result.success()
            if (row.hasUnverifiedDocument) throw IOException("Copy requires confirmation")
            saving = false
            if (!app.updateDownload(row) { put("state", "running") }) return Result.success()
            val file = app.partial(row)
            if (row.total <= 0 || file.length() != row.total) {
                val stream = app.api.refreshDetail(row.video).streams.firstOrNull {
                    it.downloadable && it.quality.trim() == row.quality.trim()
                } ?: throw MissingSource()
                DownloadTransfer(app.client, file, app.validator(row)).run(
                    stream,
                    progress = { bytes, total -> progress(row, bytes, total) },
                    notify = { percent -> setForeground(notification(percent)) },
                )
            }
            currentCoroutineContext().ensureActive()
            saving = true
            app.publish(row, tree)
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val storage = saving || e is SecurityException || e is java.io.FileNotFoundException ||
                e.message?.contains("ENOSPC") == true || e.message?.contains("EACCES") == true
            val retry = !storage && e is IOException && e !is MissingSource && row.error != "retry"
            val reason = when {
                retry -> "retry"
                e is MissingSource -> "source"
                storage -> "storage"
                e is IOException -> "network"
                else -> "interrupted"
            }
            app.updateDownload(row) {
                put("state", if (retry) "waiting_to_retry" else "failed")
                put("bytes_downloaded", app.partial(row).length()); put("error_message", reason)
            }
            return if (retry) Result.retry() else Result.failure()
        }
    }

    private suspend fun progress(row: Download, bytes: Long, total: Long) {
        if (!app.updateProgress(row, bytes, total)) throw CancellationException("Obsolete task")
    }

    private fun notification(percent: Int?): ForegroundInfo {
        val localized = app.localizedContext()
        val title = localized.getString(R.string.downloads_background)
        if (Build.VERSION.SDK_INT >= 26) {
            app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(GROUP, title, NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(app, GROUP)
            .setSmallIcon(android.R.drawable.stat_sys_download).setGroup(GROUP)
            .setContentTitle(title).setContentText(localized.getString(R.string.downloads_processing))
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(100, percent ?: 0, percent == null)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(notificationId, notification)
    }
}
