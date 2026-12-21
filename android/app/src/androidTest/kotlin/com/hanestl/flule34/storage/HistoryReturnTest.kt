package com.hanestl.flule34.storage

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import com.hanestl.flule34.player.PlaybackPauseHandle
import com.hanestl.flule34.player.VideoPlayer
import java.net.InetAddress
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Rule
import org.junit.Test

class HistoryReturnTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun pausedReturnDoesNotRetimestampAndDeletionDropsHeldPosition() {
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".regression.nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val clip = InstrumentationRegistry.getInstrumentation().context.assets.open("haru-colors.mp4").use { it.readBytes() }
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val from = request.getHeader("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
                    if (from !in clip.indices) return MockResponse().setResponseCode(416)
                    val reply = MockResponse().setHeader("Content-Type", "video/mp4").setHeader("ETag", "\"history\"")
                        .setHeader("Accept-Ranges", "bytes").setHeader("Cache-Control", "private")
                    if (from > 0) reply.setResponseCode(206).setHeader("Content-Range", "bytes $from-${clip.lastIndex}/${clip.size}")
                    return reply.setBody(Buffer().write(clip, from, clip.size - from))
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val url = "http://127.0.0.1:${server.port}/clip.mp4"
            val video = Video(Site.R34, UUID.randomUUID().toString(), "History test", url)
            val detail = Detail(video, listOf(Stream(url, "180p")))
            val shown = mutableStateOf(false)
            val handle = PlaybackPauseHandle()
            val settings = mapOf("autoplay" to false, "loop" to false, PRIVATE_MODE to false, "rememberPlaybackProgress" to true)
            val original = settings.keys.associateWith { key ->
                if (app.prefs.contains(key)) app.prefs.getBoolean(key, false) else null
            }
            fun ready() = ui.waitUntil(10_000) { ui.runOnUiThread {
                handle.current?.let { it.playbackState == Player.STATE_READY && !it.playWhenReady &&
                    it.bufferedPosition > it.currentPosition && !it.isLoading } == true
            } }
            fun open() {
                ui.runOnIdle { shown.value = true }
                ready()
            }
            fun leave() {
                ui.runOnIdle { shown.value = false }
                ui.waitUntil(3_000) { ui.runOnUiThread { handle.current == null } }
            }
            // The store serializes this read behind final writes from the departing screen.
            fun row() = runBlocking { app.store.history().singleOrNull { it.video.storageId == video.storageId } }
            try {
                app.prefs.edit().apply { settings.forEach { (key, value) -> putBoolean(key, value) } }.apply()
                runBlocking { app.store.record(video, 5_000, 10_000) }
                val seeded = requireNotNull(row())
                ui.setContent {
                    if (shown.value) MaterialTheme {
                        VideoPlayer(detail, onBack = {}, pauseHandle = handle, currentDetail = { it === detail })
                    }
                }
                open()
                val first = ui.runOnIdle {
                    val player = requireNotNull(handle.current)
                    check(player.currentPosition == 5_000L)
                    requireNotNull(player.currentMediaItem)
                }
                leave()
                check(row() == seeded)
                open()
                ui.runOnIdle {
                    val player = requireNotNull(handle.current)
                    check(player.currentMediaItem === first)
                    player.seekTo(6_000L)
                }
                ready()
                leave()
                val sought = requireNotNull(row())
                check(sought.positionMs == 6_000L)
                open()
                ui.runOnIdle { check(handle.current?.currentMediaItem === first) }
                leave()
                check(row() == sought)
                runBlocking { app.store.removeLocal(LocalShelf.BROWSE, listOf(video)) }
                open()
                ui.runOnIdle { check(handle.current?.currentPosition == 0L) }
                leave()
                check(row() == null)
            } finally {
                try {
                    ui.runOnIdle { handle.pause(); shown.value = false }
                    ui.waitForIdle()
                    runBlocking { app.store.removeHistory(video) }
                } finally {
                    app.prefs.edit().apply {
                        original.forEach { (key, value) -> if (value == null) remove(key) else putBoolean(key, value) }
                    }.apply()
                }
            }
        }
    }
}
