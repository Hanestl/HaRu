package com.hanestl.flule34.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.LocalQueue
import com.hanestl.flule34.account.Page
import com.hanestl.flule34.account.PlaylistDialog
import com.hanestl.flule34.account.QueueSession
import com.hanestl.flule34.account.QueueMode
import com.hanestl.flule34.account.Shelf
import com.hanestl.flule34.account.ShelfKey
import com.hanestl.flule34.account.ShelfPages
import com.hanestl.flule34.account.invalidateShelfCache
import com.hanestl.flule34.account.rememberPlaylistQueue
import com.hanestl.flule34.account.rememberShelfPages
import com.hanestl.flule34.account.rememberTasks
import com.hanestl.flule34.downloads.DownloadsScreen
import com.hanestl.flule34.downloads.deleteDownload
import com.hanestl.flule34.downloads.findDownload
import com.hanestl.flule34.downloads.insertDownload
import com.hanestl.flule34.downloads.updateDownload
import com.hanestl.flule34.storage.LocalStore
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class QueuePlaybackTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    // Use Main directly while stopped: waiting for Compose idleness or advancing the
    // test frame clock here would mask a dependency on window recomposition.
    private fun PlaybackService.awaitPlaying(video: Video) = runBlocking {
        withContext(Dispatchers.Main) {
            withTimeout(12_000) {
                while (selected?.url != File(java.net.URI(video.url)).path || !player.isPlaying) {
                    check(!error) { "Failed to play ${video.title}" }
                    delay(40)
                }
            }
        }
    }

    @Test fun stoppedActivityAdvancesAcrossPagesAndResumeKeepsTheSameMedia() = withQueue { service, videos, loads ->
        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        val stoppedMedia: androidx.media3.common.MediaItem?
        try {
            for (next in videos.drop(1)) {
                ui.runOnUiThread { service.player.seekTo(service.player.duration - 400) }
                service.awaitPlaying(next)
                assertEquals(Lifecycle.State.CREATED, scenario.state)
            }
            stoppedMedia = ui.runOnUiThread { service.player.currentMediaItem }
        } finally {
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
        ui.onNodeWithText("3/3").assertExists()
        ui.runOnIdle {
            assertEquals(videos, loads)
            assertEquals(File(java.net.URI(videos.last().url)).path, service.selected?.url)
            assertSame(stoppedMedia, service.player.currentMediaItem)
            check(service.player.isPlaying)
        }
    }

    @Test fun automaticAdvanceKeepsFullscreen() = withQueue { service, videos, _ ->
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.player_full)).performClick()
        ui.onNodeWithTag("fullscreen-gestures").assertExists()
        ui.runOnUiThread { service.player.seekTo(service.player.duration - 400) }
        service.awaitPlaying(videos[1])
        ui.onNodeWithTag("fullscreen-gestures").assertExists()
    }

    @Test fun stopAtEndDoesNotAppendButManualNextUsesOneRequest() = withQueue { service, videos, loads ->
        ui.onNodeWithTag("queue-mode").performClick()
        ui.onNodeWithTag("queue-mode-STOP").performClick()
        val app = ui.activity.application as HaruApp
        ui.runOnIdle {
            assertEquals("STOP", app.prefs.getString("queueMode", null))
            service.player.seekTo(service.player.duration - 350L)
        }
        ui.waitUntil(10_000) {
            ui.runOnUiThread { service.player.playbackState == Player.STATE_ENDED && !service.player.isPlaying }
        }
        ui.runOnIdle { assertEquals(listOf(videos[0]), loads) }
        ui.onNodeWithText("1/1").assertIsDisplayed()
        ui.onNodeWithTag("queue-next").performClick()
        service.awaitPlaying(videos[1])
        ui.runOnIdle { assertEquals(videos.take(2), loads) }
    }

    @Test fun randomNextUsesTheReservationAndPreviousRetracesActualPlayback() = withPlayback { service, videos, open ->
        val session = QueueSession(videos.first(), LocalQueue(videos))
        ui.setContent {
            MaterialTheme {
                if (open.value) PlaylistDialog(videos, session.current, true, { error("Unexpected next page") },
                    { error("Unexpected close") }, "Random", loadDetail = { item(it) }, session = session)
            }
        }
        ui.waitForIdle()
        service.awaitPlaying(videos.first())
        ui.onNodeWithTag("queue-mode").performClick()
        ui.onNodeWithTag("queue-mode-RANDOM").performClick()
        val expected = ui.runOnIdle {
            requireNotNull(session.traversal.preload(videos, 0, QueueMode.RANDOM, true, emptySet()))
        }
        ui.runOnIdle { service.player.seekTo(service.player.duration - 400L) }
        service.awaitPlaying(expected)
        ui.onNodeWithTag("queue-previous").performClick()
        service.awaitPlaying(videos.first())
        ui.onNodeWithTag("queue-next").performClick()
        service.awaitPlaying(expected)
        ui.onNodeWithTag("queue-next").performClick()
        service.awaitPlaying(videos.single { it != expected && it != videos.first() })
    }

    @Test fun footerLoadsOnlyWhenVisibleAndSharesThePendingPageWithNext() = withPlayback { service, videos, open ->
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val pages = ShelfPages { n ->
            if (n == 1) Page(videos = videos.take(1)) else {
                if (n > 2) return@ShelfPages Page()
                calls++
                if (calls == 1) throw IOException("Offline")
                gate.await()
                Page(videos = videos.drop(1))
            }
        }
        runBlocking { withContext(Dispatchers.Main) { pages.load(1) } }
        ui.setContent {
            MaterialTheme {
                if (open.value) PlaylistDialog(pages.content.videos, videos.first(), pages.end,
                    { pages.load(pages.number + 1) }, { error("Unexpected close") }, "Paged",
                    loadDetail = { item(it) }, queuePages = pages)
            }
        }
        ui.waitForIdle()
        service.awaitPlaying(videos.first())
        ui.runOnIdle { assertEquals(0, calls) }
        ui.onNodeWithTag("queue-list-tab").performClick()
        ui.onNodeWithTag("queue-append-retry").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(2, calls) }
        ui.onNodeWithTag("queue-next").performClick()
        ui.runOnIdle { assertEquals(2, calls); gate.complete(Unit) }
        ui.waitForIdle()
        service.awaitPlaying(videos[1])
        ui.runOnIdle { assertEquals(2, calls) }
    }

    @Test fun mixedLocalQueueKeepsEqualIdsDistinctAndShuffleKeepsPlayingItem() = withPlayback { service, videos, open ->
        val first = videos.first()
        val second = videos[1].copy(site = Site.HANIME, id = first.id)
        val queue = LocalQueue(listOf(first, second, videos.last()))
        val session = QueueSession(first, queue)
        ui.setContent {
            MaterialTheme {
                if (open.value) PlaylistDialog(queue.videos, session.current, true, { error("Unexpected page") },
                    { error("Unexpected close") }, "Local", loadDetail = { item(it) }, session = session)
            }
        }
        ui.waitForIdle()
        service.awaitPlaying(first)
        ui.onNodeWithTag("queue-list-tab").performClick()
        ui.onNodeWithText(second.title).performScrollTo().performClick()
        service.awaitPlaying(second)
        ui.onNodeWithTag("queue-entry-1").assertExists()
        ui.onNodeWithText("2/3").assertExists()
        val media = ui.runOnIdle { service.player.currentMediaItem }
        val menu = ui.onNodeWithTag("queue-mode")
        menu.performClick()
        ui.onNodeWithTag("queue-mode-RANDOM").performClick()
        ui.onNodeWithText("2/3").assertExists()
        menu.performClick()
        ui.onNodeWithTag("queue-mode-ALL").performClick()
        ui.onNodeWithText("2/3").assertExists()
        ui.runOnIdle {
            assertSame(media, service.player.currentMediaItem)
            assertEquals(second, session.current)
        }
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).assertIsDisplayed().performClick()
        service.awaitPlaying(videos.last())
    }

    @Test fun recreateAfterPlaylistEditKeepsSecondPageAndNextCursor() = withPlayback { service, videos, open ->
        val key = ShelfKey(Site.R34, UUID.randomUUID().toString(), Shelf.PLAYLISTS, id = "list")
        val reads = mutableListOf<Int>()
        val loads = mutableListOf<Video>()
        var mounted: ShelfPages? = null
        fun mount() {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        if (open.value) {
                            val queue = rememberPlaylistQueue(key)
                            val pages = rememberShelfPages(rememberTasks(), cacheKey = key, queue = queue) { n ->
                                reads.add(n)
                                Page(videos = listOf(videos[n - 1]))
                            }
                            androidx.compose.runtime.SideEffect { mounted = pages }
                            val session = queue.session
                            if (session == null) {
                                Button({ queue.open(videos.first()) }, enabled = pages.number > 0) {
                                    Text("Start edited queue")
                                }
                            } else if (pages.number > 0) {
                                PlaylistDialog(pages.content.videos, session.current, pages.end,
                                    { pages.load(pages.number + 1) }, queue::close, "Queue",
                                    loadDetail = { loads.add(it); item(it) }, queuePages = pages, session = session)
                            }
                        }
                    }
                }
            }
        }
        mount()
        ui.onNodeWithText("Start edited queue").performClick()
        ui.waitForIdle()
        service.awaitPlaying(videos.first())
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).assertIsDisplayed().performClick()
        service.awaitPlaying(videos[1])
        val before = ui.runOnIdle {
            // A membership edit invalidates every playlist, including the currently visible shelf.
            invalidateShelfCache(Site.R34, Shelf.PLAYLISTS)
            service.player.seekTo(17_500)
            checkNotNull(mounted) to service.player.currentMediaItem
        }
        ui.activityRule.scenario.recreate()
        mount()
        ui.onNodeWithText("2/2").assertExists()
        ui.runOnIdle {
            check(checkNotNull(mounted) !== before.first)
            assertSame(before.second, service.player.currentMediaItem)
            check(service.player.currentPosition >= 17_000 && service.player.playWhenReady)
            service.player.seekTo(service.player.duration - 400)
        }
        service.awaitPlaying(videos[2])
        ui.onNodeWithText("3/3").assertExists()
        ui.runOnIdle {
            assertEquals(listOf(1, 2, 3), reads)
            assertEquals(videos, loads)
        }
    }

    @Test fun recreateRestoresCurrentEpisodeAndContinuesQueue() = withQueue { service, videos, loads ->
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).assertIsDisplayed().performClick()
        service.awaitPlaying(videos[1])
        val media = ui.runOnIdle {
            service.player.seekTo(17_500)
            service.player.currentMediaItem
        }
        ui.activityRule.scenario.recreate()
        mountQueue()
        ui.onNodeWithText("2/2").assertExists()
        ui.runOnIdle {
            assertSame(media, service.player.currentMediaItem)
            check(service.player.currentPosition >= 17_000)
            check(service.player.playWhenReady)
            service.player.seekTo(service.player.duration - 400)
        }
        service.awaitPlaying(videos[2])
        ui.onNodeWithText("3/3").assertExists()
        ui.runOnIdle { assertEquals(videos, loads) }
    }

    @Test fun failedAutomaticAdvanceRetriesInFullscreen() = withQueue(failNext = true) { service, videos, loads ->
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.player_full)).performClick()
        ui.onNodeWithTag("fullscreen-gestures").assertExists()
        ui.runOnUiThread { service.player.seekTo(service.player.duration - 400) }
        val retry = ui.onNodeWithTag("queue-fullscreen-retry")
        ui.waitUntil(10_000) { retry.isDisplayed() }
        ui.onNodeWithTag("queue-switching").assertDoesNotExist()
        retry.performClick()
        service.awaitPlaying(videos[1])
        retry.assertDoesNotExist()
        ui.onNodeWithTag("fullscreen-gestures").assertExists()
        ui.runOnIdle { assertEquals(listOf(videos[0], videos[1], videos[1]), loads) }
    }

    // A fast database read can finish before the coroutine actually suspends.
    // Hold the history lock without writing until the commands have been issued.
    private fun <T> duringHistoryRead(app: HaruApp, video: Video, block: () -> T): T = runBlocking {
        val locked = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        launch(Dispatchers.IO) {
            app.store.record(video, 0, 60_000) {
                locked.complete(Unit)
                check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                false
            }
        }
        try {
            withTimeout(10_000) { locked.await() }
            ui.runOnUiThread { block() }
        } finally {
            release.countDown()
        }
    }

    @Test fun qualityDuringInitialReadKeepsResumeAndAutoplay() = withQueue(history = true) { service, videos, _ ->
        val app = ui.activity.application as HaruApp
        val video = videos.last()
        runBlocking { app.store.record(video, 23_000, 60_000) }
        val owner = Any()
        try {
            val chosen = duringHistoryRead(app, video) {
                service.player.pause()
                app.prefs.edit().putBoolean("autoplay", true).apply()
                val options = item(video).streams + Stream(video.url, "360p")
                service.attach(owner, Detail(video, options), true)
                check(service.player.mediaItemCount == 0)
                options.first { it != service.selected }.also(service::switchTo)
            }
            runBlocking {
                withContext(Dispatchers.Main) {
                    withTimeout(10_000) { while (!service.player.isPlaying) delay(40) }
                    assertEquals(chosen, service.selected)
                    check(service.player.currentPosition in 22_500L..26_000L)
                }
            }
        } finally {
            ui.runOnUiThread { service.detach(owner, false) }
        }
    }

    @Test fun pauseDuringPendingQueueSwitchWinsOverAutoplay() {
        val release = CompletableDeferred<Unit>()
        withQueue(nextDetail = release) { service, videos, loads ->
            ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).assertIsDisplayed().performClick()
            ui.waitUntil(10_000) { ui.runOnUiThread { videos[1] in loads } }
            ui.runOnUiThread {
                check(service.player.playWhenReady)
                service.player.pause()
                release.complete(Unit)
            }
            runBlocking {
                withContext(Dispatchers.Main) {
                    val path = File(java.net.URI(videos[1].url)).path
                    withTimeout(10_000) {
                        while (service.selected?.url != path || service.player.playbackState != Player.STATE_READY) delay(40)
                    }
                    check(!service.player.playWhenReady)
                }
            }
        }
    }

    @Test fun pausedSeekSurvivesExitDuringQualityPreparation() = withPlayback(history = true) { service, videos, _ ->
        val owner = Any()
        val video = videos.first()
        try {
            ui.runOnUiThread { service.attach(owner, item(video), true) }
            runBlocking {
                withContext(Dispatchers.Main) {
                    withTimeout(10_000) { while (service.player.playbackState != Player.STATE_READY) delay(40) }
                    check(!service.player.playWhenReady)
                    service.player.seekTo(17_500)
                    service.switchTo(Stream(video.url, "360p"))
                    check(service.player.playbackState != Player.STATE_READY)
                    // Exit in the same Main callback, before the replacement source can become ready.
                    service.detach(owner, false)
                    service.attach(owner, item(video), true)
                    withTimeout(10_000) { while (service.player.playbackState != Player.STATE_READY) delay(40) }
                    assertEquals(17_500.0, service.player.currentPosition.toDouble(), 500.0)
                }
            }
        } finally {
            ui.runOnUiThread { service.detach(owner, false) }
        }
    }

    @Test fun historyReadWaitsForFinalSeekBehindPauseSave() = withPlayback(history = true) { service, videos, _ ->
        val app = ui.activity.application as HaruApp
        val video = videos.first()
        val owner = Any()
        try {
            ui.runOnUiThread { service.attach(owner, item(video), true, queueRepeat = false) }
            service.awaitPlaying(video)
            runBlocking {
                withContext(Dispatchers.Main) {
                    // The pause save cannot return to Main until this callback suspends.
                    service.player.seekTo(9_000)
                    service.player.pause()
                    service.player.seekTo(17_500)
                    service.detach(owner, false)
                    val row = app.store.history().single { it.video.id == video.id }
                    assertEquals(17_500L, row.positionMs)
                }
            }
        } finally {
            ui.runOnUiThread { service.detach(owner, false) }
        }
    }

    @Test fun historyRemovalAndClearWaitForQueuedSaves() {
        val app = ui.activity.application
        val file = File.createTempFile("queue-history-", ".sqlite", app.cacheDir)
        val video = Video(Site.R34, "17", "Item", "https://example.org/video/17/item/")
        try {
            LocalStore(app, file.absolutePath).use { store ->
                runBlocking {
                    for (clear in listOf(false, true)) {
                        // Neither save can return to this dispatcher until we suspend.
                        val first = launch(start = CoroutineStart.UNDISPATCHED) { store.record(video, 9_000, 60_000) }
                        val last = launch(start = CoroutineStart.UNDISPATCHED) { store.record(video, 17_500, 60_000) }
                        if (clear) store.clearHistory() else store.removeHistory(video)
                        first.join()
                        last.join()
                        assertEquals(0L, store.position(video))
                    }
                }
            }
        } finally {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test fun skippingQueueItemPreservesPreviousStandalonePosition() = withQueue(history = true) { service, videos, _ ->
        ui.runOnUiThread {
            service.player.pause()
            service.player.seekTo(1_000)
        }
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).assertIsDisplayed().performClick()
        service.awaitPlaying(videos[1])
        assertStandalonePosition(service, videos.first())
    }

    @Test fun quickSkipWhilePlayingPreservesResumeAcrossSlowDetailLoad() {
        val release = CompletableDeferred<Unit>()
        withQueue(history = true, nextDetail = release) { service, videos, _ ->
            ui.runOnUiThread {
                service.player.setPlaybackSpeed(1f)
                service.player.seekTo(1_000)
            }
            ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).assertIsDisplayed().performClick()
            // Keep the outgoing item playing beyond the resume threshold before B is ready.
            runBlocking {
                withContext(Dispatchers.Main) {
                    withTimeout(12_000) { while (service.player.currentPosition < 7_000) delay(40) }
                    check(service.player.isPlaying)
                    release.complete(Unit)
                }
            }
            service.awaitPlaying(videos[1])
            assertStandalonePosition(service, videos.first())
        }
    }

    private fun assertStandalonePosition(service: PlaybackService, first: Video) {
        val app = ui.activity.application as HaruApp
        // A standalone attach serializes the resume read behind the outgoing queue save.
        val owner = Any()
        try {
            ui.runOnUiThread { service.attach(owner, item(first), true) }
            runBlocking {
                withContext(Dispatchers.Main) {
                    withTimeout(10_000) { while (service.player.playbackState != Player.STATE_READY) delay(40) }
                    assertEquals(23_000.0, service.player.currentPosition.toDouble(), 500.0)
                }
                assertEquals(23_000L, app.store.position(first))
            }
        } finally {
            ui.runOnUiThread { service.detach(owner, false) }
        }
    }

    @Test fun lastPlaybackCommandDuringInitialReadWinsOverAutoplay() = withPlayback(history = true) { service, videos, _ ->
        val app = ui.activity.application as HaruApp
        val owner = Any()
        try {
            for (autoplay in listOf(false, true)) {
                val video = if (autoplay) videos.last() else videos.first()
                runBlocking { app.store.record(video, 23_000, 60_000) }
                duringHistoryRead(app, video) {
                    app.prefs.edit().putBoolean("autoplay", autoplay).apply()
                    service.attach(owner, item(video), true)
                    check(service.player.mediaItemCount == 0)
                    service.player.play()
                    if (autoplay) service.player.pause()
                }
                runBlocking {
                    withContext(Dispatchers.Main) {
                        withTimeout(10_000) { while (service.player.playbackState != Player.STATE_READY) delay(40) }
                        assertEquals(!autoplay, service.player.playWhenReady)
                        check(service.player.currentPosition in 22_500L..26_000L)
                    }
                }
            }
        } finally {
            ui.runOnUiThread { service.detach(owner, false) }
        }
    }

    @Test fun recreateRebindsDownloadAndMissingFileStopsUnclaimedPlayback() = withPlayback { service, videos, open ->
        val app = ui.activity.application as HaruApp
        val video = videos.first()
        val file = File(java.net.URI(video.url))
        val id = UUID.randomUUID().toString()
        val scenario = ui.activityRule.scenario
        fun mount() {
            scenario.onActivity { activity ->
                activity.setContent { MaterialTheme { if (open.value) DownloadsScreen({}, {}) } }
            }
        }
        runBlocking { check(app.insertDownload(video, "720p", id, "test:$id")) }
        try {
            runBlocking {
                check(app.updateDownload(checkNotNull(app.findDownload(id))) {
                    put("state", "complete")
                    put("file_name", file.name)
                    put("file_path", file.path)
                    put("bytes_downloaded", file.length())
                    put("total_bytes", file.length())
                })
            }
            app.prefs.edit().putBoolean("autoplay", true).apply()
            mount()
            val play = ui.onNode(hasContentDescription(app.getString(R.string.downloads_play)) and
                hasAnyAncestor(hasTestTag("download-$id")))
            ui.waitUntil(10_000) { play.isDisplayed() }
            play.performClick()
            val fullscreen = ui.onNodeWithContentDescription(app.getString(R.string.player_full))
            ui.waitUntil(10_000) { fullscreen.isDisplayed() }
            service.awaitPlaying(video)
            val media = ui.runOnIdle {
                service.player.seekTo(17_500)
                service.player.currentMediaItem
            }
            scenario.recreate()
            mount()
            ui.waitUntil(10_000) { fullscreen.isDisplayed() }
            ui.runOnIdle {
                assertSame(media, service.player.currentMediaItem)
                check(service.player.currentPosition >= 17_000 && service.player.playWhenReady)
            }
            scenario.recreate()
            check(file.delete())
            mount()
            val settings = ui.onNodeWithContentDescription(app.getString(R.string.downloads_settings))
            ui.waitUntil(10_000) { settings.isDisplayed() }
            fullscreen.assertDoesNotExist()
            // The test binding keeps the service alive even if the UI never reattaches.
            runBlocking {
                withContext(Dispatchers.Main) {
                    withTimeout(15_000) { while (service.player.mediaItemCount != 0) delay(50) }
                    check(!service.player.playWhenReady && service.selected == null)
                }
            }
        } finally {
            runBlocking { app.findDownload(id)?.let { app.deleteDownload(it) } }
        }
    }

    private fun item(video: Video) = Detail(video, listOf(Stream(File(java.net.URI(video.url)).path, "720p")))

    private lateinit var mountQueue: () -> Unit

    private fun withQueue(history: Boolean = false, failNext: Boolean = false,
                          nextDetail: CompletableDeferred<Unit>? = null,
                          test: (PlaybackService, List<Video>, List<Video>) -> Unit) = withPlayback(history) { service, videos, open ->
        val loads = mutableListOf<Video>()
        val pages = ShelfPages { n -> Page(videos = listOf(videos[n - 1])) }
        runBlocking { withContext(Dispatchers.Main) { pages.load(1) } }
        mountQueue = {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        if (open.value) {
                            val queue = rememberPlaylistQueue()
                            val session = queue.session
                            if (session == null) {
                                Button({ queue.open(videos.first()) }) {
                                    Text("Start queue")
                                }
                            } else PlaylistDialog(pages.content.videos, session.current, pages.end,
                                { pages.load(pages.number + 1) }, { queue.close() }, "Queue",
                                loadDetail = { video ->
                                    loads.add(video)
                                    if (failNext && loads.size == 2) throw IOException("Offline")
                                    if (video == videos[1]) nextDetail?.await()
                                    item(video)
                                }, queuePages = pages, session = session)
                        }
                    }
                }
            }
        }
        mountQueue()
        ui.onNodeWithText("Start queue").performClick()
        // Let the click mount VideoPlayer before waiting without advancing the frame clock.
        ui.waitForIdle()
        service.awaitPlaying(videos.first())
        ui.waitForIdle()
        test(service, videos, loads)
    }

    private fun withPlayback(history: Boolean = false,
                             test: (PlaybackService, List<Video>, State<Boolean>) -> Unit) {
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val files = List(3) { File.createTempFile("queue-", ".wav", app.cacheDir) }
        val videos = files.mapIndexed { i, f -> Video(Site.R34, UUID.randomUUID().toString(), "Item $i", f.toURI().toString()) }
        val open = mutableStateOf(true)
        val bound = CompletableDeferred<PlaybackService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bound.complete((binder as PlaybackService.LocalBinder).service)
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        val keys = listOf("background", "autoplay", "rememberPlaybackProgress", "fullscreenOrientation", "queueMode")
        val saved = app.prefs.all.filterKeys { it in keys }
        var connected = false
        try {
            files.forEach(::silentWav)
            app.prefs.edit().remove("queueMode").putBoolean("background", true).putBoolean("autoplay", false)
                .putBoolean("rememberPlaybackProgress", history).putString("fullscreenOrientation", "device").apply()
            if (history) runBlocking { app.store.record(videos.first(), 23_000, 60_000) }
            val intent = Intent(app, PlaybackService::class.java).setAction(PlaybackService.LOCAL_ACTION)
            connected = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            check(connected)
            val service = runBlocking { withTimeout(10_000) { bound.await() } }
            test(service, videos, open)
        } finally {
            ui.runOnUiThread { open.value = false }
            ui.waitForIdle()
            if (connected) app.unbindService(connection)
            val restore = app.prefs.edit()
            for (key in keys) when (val value = saved[key]) {
                is String -> restore.putString(key, value)
                is Boolean -> restore.putBoolean(key, value)
                else -> restore.remove(key)
            }
            restore.apply()
            files.forEach { it.delete() }
            if (history) runBlocking { videos.forEach { app.store.removeHistory(it) } }
        }
    }
}
