package com.hanestl.flule34.downloads

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
