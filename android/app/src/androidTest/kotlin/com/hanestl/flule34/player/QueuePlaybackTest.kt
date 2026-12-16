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
import androidx.compose.runtime.mutableStateOf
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
import com.hanestl.flule34.account.Page
import com.hanestl.flule34.account.PlaylistDialog
import com.hanestl.flule34.account.ShelfPages
import com.hanestl.flule34.account.rememberPlaylistQueue
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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

    @Test fun recreateRestoresCurrentEpisodeAndContinuesQueue() = withQueue { service, videos, loads ->
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).performScrollTo().performClick()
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

    @Test fun qualityDuringInitialReadKeepsResumeAndAutoplay() = withQueue(history = true) { service, videos, _ ->
        val app = ui.activity.application as HaruApp
        val video = videos.last()
        runBlocking { app.store.record(video, 23_000, 60_000) }
        val owner = Any()
        try {
            val chosen = ui.runOnUiThread {
                service.player.pause()
                app.prefs.edit().putBoolean("autoplay", true).apply()
                // The IO read cannot resume on Main until this callback returns.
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

    @Test fun skippingQueueItemPreservesPreviousStandalonePosition() = withQueue(history = true) { service, videos, _ ->
        val app = ui.activity.application as HaruApp
        val first = videos.first()
        ui.runOnUiThread {
            service.player.pause()
            service.player.seekTo(1_000)
        }
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).performScrollTo().performClick()
        service.awaitPlaying(videos[1])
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

    private fun item(video: Video) = Detail(video, listOf(Stream(File(java.net.URI(video.url)).path, "720p")))

    private lateinit var mountQueue: () -> Unit

    private fun withQueue(history: Boolean = false, failNext: Boolean = false,
                          test: (PlaybackService, List<Video>, List<Video>) -> Unit) {
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val files = List(3) { File.createTempFile("queue-", ".wav", app.cacheDir) }
        val videos = files.mapIndexed { i, f -> Video(Site.R34, UUID.randomUUID().toString(), "Item $i", f.toURI().toString()) }
        val loads = mutableListOf<Video>()
        val pages = ShelfPages { n -> Page(videos = listOf(videos[n - 1])) }
        val open = mutableStateOf(true)
        val bound = CompletableDeferred<PlaybackService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bound.complete((binder as PlaybackService.LocalBinder).service)
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        val keys = listOf("background", "autoplay", "rememberPlaybackProgress", "fullscreenOrientation")
        val saved = app.prefs.all.filterKeys { it in keys }
        var connected = false
        try {
            files.forEach(::silentWav)
            app.prefs.edit().putBoolean("background", true).putBoolean("autoplay", false)
                .putBoolean("rememberPlaybackProgress", history).putString("fullscreenOrientation", "device").apply()
            runBlocking {
                if (history) app.store.record(videos.first(), 23_000, 60_000)
                withContext(Dispatchers.Main) { pages.load(1) }
            }
            val intent = Intent(app, PlaybackService::class.java).setAction(PlaybackService.LOCAL_ACTION)
            connected = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            check(connected)
            val service = runBlocking { withTimeout(10_000) { bound.await() } }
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
