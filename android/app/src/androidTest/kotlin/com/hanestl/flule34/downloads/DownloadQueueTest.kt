package com.hanestl.flule34.downloads

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadQueueTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
    private val manager = WorkManager.getInstance(app)

    // Exercise real WorkManager scheduling without letting a worker reach either site.
    private suspend fun occupySlots(count: Int, test: suspend () -> Unit) {
        if (count == 0) test() else app.downloadSlots.withSlot { occupySlots(count - 1, test) }
    }

    private fun unfinished(row: Download) = manager.getWorkInfosForUniqueWork(row.task)
        .get(10, TimeUnit.SECONDS).filterNot { it.state.isFinished }

    @Test fun onlyLocalDocumentRechecksCanRunOffline() = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Recheck", "https://example.invalid/")
        val id = video.recordId("720p")
        suspend fun current() = checkNotNull(app.findDownload(id))
        val normal = if (app.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val local = "content://com.android.externalstorage.documents/tree/primary%3AFolder/document/primary%3AFolder%2Ffile"
        val remote = "content://cloud.example.invalid/tree/folder/document/file"
        withTimeout(30_000) {
            occupySlots(app.parallelism) {
                try {
                    assertTrue(app.enqueue(video, "720p") { _, _ -> Unit })
                    suspend fun retry(path: String, expected: NetworkType, newCopy: Boolean = false) {
                        assertTrue(app.updateDownload(current()) {
                            put("state", "failed"); put("file_path", path)
                        })
                        assertTrue(app.restart(current(), confirmUnavailable = newCopy))
                        val queued = current()
                        assertEquals(if (newCopy) "" else path, queued.path)
                        assertEquals(expected, unfinished(queued).single().constraints.requiredNetworkType)
                        app.pause(queued)
                    }
                    retry(local, NetworkType.NOT_REQUIRED)
                    retry("content://com.android.providers.downloads.documents/tree/downloads/document/42", NetworkType.NOT_REQUIRED)
                    retry(remote, normal)
                    retry(local, normal, newCopy = true)
                } finally {
                    withContext(NonCancellable) {
                        app.findDownload(id)?.let { app.removeDownloads(listOf(it), DeleteMode.RECORDS) }
                    }
                }
            }
        }
    }

    @Test fun cancellationDuringSchedulingFinishesHandoffAndFailureIsRetryable() = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Queue", "https://example.invalid/")
        val id = video.recordId("720p")
        suspend fun current() = checkNotNull(app.findDownload(id))
        withTimeout(30_000) {
            occupySlots(app.parallelism) {
                val committed = CompletableDeferred<String>()
                val release = CompletableDeferred<Unit>()
                val submitted = CompletableDeferred<String>()
                val caller = launch {
                    app.enqueue(video, "720p") { record, task ->
                        assertEquals(id, record)
                        committed.complete(task)
                        release.await()
                        submitted.complete(task)
                    }
                }
                try {
                    val token = committed.await()
                    val row = current()
                    assertEquals(token, row.task)
                    caller.cancel()
                    release.complete(Unit)
                    caller.join()
                    assertTrue(submitted.isCompleted)
                    assertEquals(token, submitted.await())
                    assertTrue(app.updateDownload(row) { put("state", "running") })
                    val revision = downloadChanges.records.value
                    assertTrue(app.updateProgress(row, 4, 12))
                    assertEquals(revision, downloadChanges.records.value)
                    assertEquals(DownloadProgress(4, 12), downloadChanges.progress.value[token])
                    assertEquals(4L, current().bytes)
                    app.pause(row)
                    val paused = current()
                    assertNull(downloadChanges.progress.value[token])
                    assertFalse(app.updateProgress(row, 9, 12))
                    assertNull(downloadChanges.progress.value[token])
                    try {
                        app.restart(paused) { _, _ -> throw IllegalStateException("scheduler unavailable") }
                        fail("restart should report the scheduling failure")
                    } catch (expected: IllegalStateException) {
                        assertEquals("scheduler unavailable", expected.message)
                    }
                    val failed = current()
                    assertNotEquals(paused.task, failed.task)
                    assertEquals("failed", failed.state)
                    assertEquals("interrupted", failed.error)
                    assertTrue(failed.canRetry(null))
                } finally {
                    release.complete(Unit)
                    withContext(NonCancellable) {
                        caller.cancelAndJoin()
                        app.findDownload(id)?.let { app.removeDownloads(listOf(it), DeleteMode.RECORDS) }
                    }
                }
            }
        }
    }

    @Test fun pauseSurvivesRestoreWhileTransferStillHoldsFileLock() = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Pause", "https://example.invalid/")
        val id = video.recordId("720p")
        suspend fun current() = checkNotNull(app.findDownload(id))
        withTimeout(30_000) {
            occupySlots(app.parallelism) {
                try {
                    assertTrue(app.enqueue(video, "720p"))
                    val initial = current()
                    val work = unfinished(initial).single()
                    assertTrue(app.updateProgress(initial, 2, 9))
                    val pausing = downloadFiles.withLock(id) {
                        val action = launch { app.pause(initial) }
                        manager.getWorkInfoByIdFlow(work.id).first { it?.state == WorkInfo.State.CANCELLED }
                        // At this boundary a crash loses all remaining pause work, including the byte recount.
                        val paused = current()
                        assertEquals("paused", paused.state)
                        assertNotEquals(initial.task, paused.task)
                        assertFalse(app.updateProgress(initial, 4, 9))
                        restoreDownloads(app)
                        assertTrue(unfinished(initial).isEmpty())
                        assertTrue(unfinished(paused).isEmpty())
                        app.partial(initial).writeBytes(byteArrayOf(1, 2, 3))
                        action
                    }
                    pausing.join()
                    assertEquals(3L, current().bytes)
                } finally {
                    withContext(NonCancellable) {
                        app.findDownload(id)?.let { app.removeDownloads(listOf(it), DeleteMode.RECORDS) }
                    }
                }
            }
        }
    }

    @Test fun failedDeletionRetiresWorkAcrossRestoreAndAllowsManualRetry() = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Remove", "https://example.invalid/")
        val id = video.recordId("720p")
        val trigger = "fail_remove_${video.id.replace("-", "")}"
        suspend fun current() = checkNotNull(app.findDownload(id))
        withTimeout(30_000) {
            occupySlots(app.parallelism) {
                try {
                    assertTrue(app.enqueue(video, "720p"))
                    val initial = current()
                    val data = byteArrayOf(8, 7, 6)
                    app.partial(initial).writeBytes(data)
                    app.store.withDb { db ->
                        db.execSQL("""
                            CREATE TEMP TRIGGER $trigger BEFORE DELETE ON download_records
                            WHEN OLD.id = '$id' BEGIN SELECT RAISE(ABORT, 'simulated delete failure'); END
                        """)
                    }
                    assertTrue(app.updateProgress(initial, 3, 9))
                    val revision = downloadChanges.records.value
                    val result = app.removeDownloads(listOf(initial), DeleteMode.RECORDS)
                    assertEquals(1, result.failed)
                    assertEquals(revision + 1, downloadChanges.records.value)
                    assertNull(downloadChanges.progress.value[initial.task])
                    val paused = current()
                    assertEquals("paused", paused.state)
                    assertNotEquals(initial.task, paused.task)
                    assertFalse(app.updateProgress(initial, 1, 9))
                    assertArrayEquals(data, app.partial(paused).readBytes())
                    restoreDownloads(app)
                    assertEquals(paused, current())
                    assertTrue(unfinished(initial).isEmpty())
                    assertTrue(unfinished(paused).isEmpty())
                    assertTrue(app.restart(paused))
                    assertEquals(1, unfinished(current()).size)
                } finally {
                    withContext(NonCancellable) {
                        app.store.withDb { it.execSQL("DROP TRIGGER IF EXISTS $trigger") }
                        app.findDownload(id)?.let { app.removeDownloads(listOf(it), DeleteMode.RECORDS) }
                    }
                }
            }
        }
    }

    @Test fun bulkRemovalInvalidatesOnceAndStaleSelectionDoesNotInvalidate() = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val videos = List(3) { Video(Site.R34, UUID.randomUUID().toString(), "Bulk", "https://example.invalid/") }
        try {
            val rows = videos.map { video ->
                assertTrue(app.enqueue(video, "720p") { _, _ -> Unit })
                val row = checkNotNull(app.findDownload(video.recordId("720p")))
                assertTrue(app.updateProgress(row, 4, 9))
                row
            }
            val selected = rows.take(2)
            val revision = downloadChanges.records.value
            assertEquals(RemovalResult(2, 2), app.removeDownloads(selected, DeleteMode.RECORDS))
            assertEquals(revision + 1, downloadChanges.records.value)
            selected.forEach { row ->
                assertNull(app.findDownload(row.id))
                assertNull(downloadChanges.progress.value[row.task])
            }
            assertEquals(RemovalResult(2, 0), app.removeDownloads(selected, DeleteMode.RECORDS))
            assertEquals(revision + 1, downloadChanges.records.value)
            assertEquals(DownloadProgress(4, 9), downloadChanges.progress.value[rows.last().task])
        } finally {
            withContext(NonCancellable) {
                val remaining = videos.mapNotNull { app.findDownload(it.recordId("720p")) }
                app.removeDownloads(remaining, DeleteMode.RECORDS)
            }
        }
    }

    @Test fun rapidActionsAndRepeatedRestoreKeepOneWorkerAndRejectStaleUpdates() = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Queue", "https://example.invalid/")
        val id = video.recordId("720p")
        suspend fun current() = checkNotNull(app.findDownload(id))
        withTimeout(30_000) {
            occupySlots(app.parallelism) {
                try {
                    assertEquals(1, List(6) { async { app.enqueue(video, "720p") } }.awaitAll().count { it })
                    val initial = current()
                    val work = unfinished(initial).single()
                    repeat(2) { restoreDownloads(app) }
                    assertEquals(work.id, unfinished(initial).single().id)
                    app.partial(initial).writeBytes(byteArrayOf(1, 2))
                    List(4) { async { app.pause(initial) } }.awaitAll()
                    val paused = current()
                    assertEquals("paused", paused.state)
                    assertEquals(2L, paused.bytes)
                    assertTrue(unfinished(initial).isEmpty())
                    assertEquals(1, List(4) { async { app.restart(paused) } }.awaitAll().count { it })
                    val resumed = current()
                    assertNotEquals(initial.task, resumed.task)
                    assertFalse(app.updateDownload(initial) { put("state", "failed") })
                    app.pause(initial)
                    assertEquals(0, app.removeDownloads(listOf(paused), DeleteMode.RECORDS).deleted)
                    assertEquals(resumed, current())
                    // Simulate a committed active row with no corresponding WorkRequest.
                    manager.cancelUniqueWork(resumed.task).result.get(10, TimeUnit.SECONDS)
                    assertTrue(unfinished(resumed).isEmpty())
                    restoreDownloads(app)
                    assertEquals(1, unfinished(resumed).size)
                    val deleted = List(4) { async { app.removeDownloads(listOf(resumed), DeleteMode.RECORDS) } }
                    assertEquals(1, deleted.awaitAll().sumOf { it.deleted })
                    assertTrue(unfinished(resumed).isEmpty())
                    assertNull(app.findDownload(id))
                    assertFalse(app.partial(resumed).exists())
                } finally {
                    withContext(NonCancellable) {
                        app.findDownload(id)?.let { app.removeDownloads(listOf(it), DeleteMode.RECORDS) }
                    }
                }
            }
        }
    }
}
