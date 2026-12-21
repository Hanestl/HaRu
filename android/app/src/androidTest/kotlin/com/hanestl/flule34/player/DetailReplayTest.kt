package com.hanestl.flule34.player

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavHostController
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.allViews
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DetailReplayTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    // Sample the decoder output, not the black Compose background or control overlay.
    private fun pixel(view: SurfaceView): Int {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        PixelCopy.request(view, bitmap, { status ->
            result = status
            latch.countDown()
        }, Handler(Looper.getMainLooper()))
        check(latch.await(3, TimeUnit.SECONDS)) { "No video surface copy completed" }
        return try {
            if (result == PixelCopy.SUCCESS) bitmap.getPixel(4, 4) else Color.TRANSPARENT
        } finally { bitmap.recycle() }
    }

    @Test fun reenterReadyH264WithoutLoadingOrReadingAgain() = exercise(reusable = true)
    @Test fun reenterLoopingH264AfterPrefetchSettles() = exercise(reusable = true, loop = true)
    @Test fun reenterAfterPlayingH264KeepsPosition() = exercise(reusable = true, watched = true)
    @Test fun popDetailThenOpenFromListRetainsPlayback() = exercise(reusable = true, watched = true, navigate = true)
    @Test fun noStoreAlwaysStartsANewMediaRequest() = exercise(reusable = false)

    private fun exercise(reusable: Boolean, loop: Boolean = false, watched: Boolean = false, navigate: Boolean = false) {
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val settings = app.prefs.all
        val bytes = runner.context.assets.open("haru-colors.mp4").use { it.readBytes() }
        val served = AtomicLong()
        val shown = mutableStateOf(true)
        val handle = PlaybackPauseHandle()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val from = request.getHeader("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
                val count = bytes.size - from
                val reply = MockResponse().setHeader("Content-Type", "video/mp4")
                    .setHeader("Cache-Control", if (reusable) "private" else "no-store")
                    .setHeader("Accept-Ranges", "bytes").setHeader("ETag", "\"fixture\"")
                if (from > 0) reply.setResponseCode(206).setHeader("Content-Range",
                    "bytes $from-${bytes.lastIndex}/${bytes.size}")
                served.addAndGet(count.toLong())
                return reply.setBody(Buffer().write(bytes, from, count))
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val url = "http://127.0.0.1:${server.port}/clip.mp4"
        val item = Detail(Video(Site.R34, UUID.randomUUID().toString(), "Local H264", url), listOf(Stream(url, "180p")))
        fun surface() = ui.runOnUiThread {
            ui.activity.window.decorView.allViews.filterIsInstance<SurfaceView>().singleOrNull()
                ?.takeIf { it.holder.surface.isValid }
        }
        fun hasRed() = surface()?.let { Color.red(pixel(it)) > 180 } == true
        try {
            // Short clips can preload several loop iterations before the first frame is drawn.
            app.prefs.edit().putBoolean("autoplay", false).putBoolean("loop", loop)
                .putBoolean("rememberPlaybackProgress", watched).apply()
            val cold = SystemClock.elapsedRealtime()
            lateinit var nav: NavHostController
            ui.setContent {
                if (shown.value) MaterialTheme {
                    if (navigate) {
                        nav = rememberNavController()
                        NavHost(nav, "list", enterTransition = { EnterTransition.None },
                            exitTransition = { ExitTransition.None }, popEnterTransition = { EnterTransition.None },
                            popExitTransition = { ExitTransition.None }) {
                            composable("list") {}
                            composable("detail") {
                                VideoPlayer(item, onBack = { nav.popBackStack() }, pauseHandle = handle,
                                    currentDetail = { it === item })
                            }
                        }
                    } else VideoPlayer(item, onBack = {}, pauseHandle = handle, currentDetail = { it === item })
                }
            }
            if (navigate) ui.runOnIdle { nav.navigate("detail") }
            ui.waitUntil(10_000) { hasRed() }
            val coldMs = SystemClock.elapsedRealtime() - cold
            var lastBytes = served.get()
            var quietSince = SystemClock.elapsedRealtime()
            ui.waitUntil(5_000) { ui.runOnUiThread {
                val ready = handle.current?.let { it.playbackState == Player.STATE_READY && !it.isLoading } == true
                val now = SystemClock.elapsedRealtime()
                val total = served.get()
                if (!ready || total != lastBytes) quietSince = now
                lastBytes = total
                ready && (!loop || now - quietSince >= 500L)
            } }
            val first = ui.runOnIdle { requireNotNull(handle.current) }
            if (watched) {
                ui.runOnIdle { first.play() }
                ui.waitUntil(5_000) { ui.runOnUiThread { first.currentPosition >= 800L } }
            }
            val watchedMs = ui.runOnIdle { first.currentPosition }
            val oldSurface = requireNotNull(surface())
            val media = ui.runOnIdle { requireNotNull(first.currentMediaItem) }
            val before = served.get()
            check(before > 0)
            val buffered = ui.runOnIdle { first.bufferedPosition }
            check(buffered > 0)
            val buffering = AtomicInteger()
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING) buffering.incrementAndGet()
                }
            }
            ui.runOnIdle {
                if (reusable) first.addListener(listener)
                if (navigate) check(nav.popBackStack()) else shown.value = false
            }
            ui.waitUntil(3_000) { surface() == null && ui.runOnUiThread { handle.current == null } }
            if (reusable) ui.runOnIdle {
                check(!first.playWhenReady && !first.isPlaying && !first.isLoading)
                assertEquals(Player.STATE_READY, first.playbackState)
                assertSame(media, first.currentMediaItem)
            }
            assertEquals(before, served.get())
            val start = SystemClock.elapsedRealtime()
            ui.runOnUiThread { if (navigate) nav.navigate("detail") else shown.value = true }
            ui.waitUntil(10_000) { hasRed() }
            val elapsed = SystemClock.elapsedRealtime() - start
            ui.onNodeWithTag("player-starting").assertDoesNotExist()
            ui.onNodeWithTag("player-starting-spinner").assertDoesNotExist()
            assertNotSame(oldSurface, surface())
            val second = ui.runOnIdle { requireNotNull(handle.current) }
            val remaining = ui.runOnIdle {
                if (reusable) {
                    assertSame(first, second)
                    if (watched) assertTrue(second.currentPosition >= watchedMs)
                    assertSame(media, second.currentMediaItem)
                    assertEquals(Player.STATE_READY, second.playbackState)
                    assertEquals(0, buffering.get())
                    assertTrue(second.bufferedPosition >= buffered)
                    second.removeListener(listener)
                } else assertNotSame(media, second.currentMediaItem)
                second.bufferedPosition
            }
            val delta = served.get() - before
            if (reusable) assertEquals(0L, delta) else assertTrue(delta > 0)
            runner.sendStatus(2, Bundle().apply {
                putString("stream", "DetailReplay: nav=$navigate reuse=$reusable loop=$loop watchedMs=$watchedMs coldMs=$coldMs redMs=$elapsed " +
                    "bufferMs=$buffered->$remaining firstBytes=$before extraBytes=$delta\n")
            })
            ui.runOnIdle { second.seekTo(7_000L); second.play() }
            ui.waitUntil(5_000) { surface()?.let { Color.blue(pixel(it)) > 180 } == true }
            ui.runOnIdle { assertEquals(if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF, second.repeatMode) }
        } finally {
            if (watched) app.prefs.edit().putBoolean("rememberPlaybackProgress", false).commit()
            ui.runOnIdle { handle.pause(); shown.value = false }
            ui.waitForIdle()
            if (watched) runBlocking { app.store.removeHistory(item.video) }
            app.prefs.edit().apply {
                for (key in listOf("autoplay", "rememberPlaybackProgress", "loop")) {
                    val value = settings[key] as? Boolean
                    if (value == null) remove(key) else putBoolean(key, value)
                }
            }.apply()
            server.shutdown()
        }
    }
}
