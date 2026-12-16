package com.hanestl.flule34.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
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
import java.io.File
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

    private fun withQueue(history: Boolean = false, test: (PlaybackService, List<Video>, List<Video>) -> Unit) {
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
            ui.setContent {
                MaterialTheme {
                    if (open.value) PlaylistDialog(pages.content.videos, videos.first(), pages.end,
                        { pages.load(pages.number + 1) }, { open.value = false }, "Queue",
                        loadDetail = { loads.add(it); item(it) }, queuePages = pages)
                }
            }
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
