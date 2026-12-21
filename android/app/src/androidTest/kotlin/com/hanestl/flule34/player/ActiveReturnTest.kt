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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.test.hasTestTag
import java.io.Closeable
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

// The first 2,822 bytes of haru-colors.mp4 end at the 5 s keyframe boundary. Hold the
// response open there so playback is READY and still loading when the user leaves.
private class SlowClip(private val data: ByteArray) : Closeable {
    val split = 2822
    val bytes = AtomicInteger()
    val offsets = CopyOnWriteArrayList<Int>()
    val disconnected = CountDownLatch(1)
    val resumeTail = CountDownLatch(1)
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}/active.mp4"
    @Volatile private var current: Socket? = null
    private val worker = thread(name = "active-return-fixture", isDaemon = true) {
        while (!server.isClosed) {
            try {
                server.accept().use { socket ->
                    current = socket
                    if (!server.isClosed) respond(socket)
                }
            } catch (_: IOException) {
                // Closing a connection is part of the player teardown under test.
            } finally { current = null }
        }
    }

    private fun respond(socket: Socket) {
        socket.soTimeout = 15_000
        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
        var from = 0
        while (true) {
            val header = input.readLine() ?: return
            if (header.isBlank()) break
            if (header.startsWith("Range:", true)) from = header.substringAfter("bytes=").substringBefore('-').toInt()
        }
        offsets.add(from)
        val output = socket.getOutputStream()
        val headers = buildString {
            if (from == 0) append("HTTP/1.1 200 OK\r\n") else {
                append("HTTP/1.1 206 Partial Content\r\n")
                append("Content-Range: bytes $from-${data.lastIndex}/${data.size}\r\n")
            }
            append("Content-Type: video/mp4\r\nAccept-Ranges: bytes\r\n")
            append("Content-Length: ${data.size - from}\r\nConnection: close\r\n")
            append("ETag: \"fixture-active\"\r\nCache-Control: private\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
        if (offsets.size == 1) {
            output.write(data, 0, split)
            output.flush()
            bytes.addAndGet(split)
            try {
                if (input.read() == -1) disconnected.countDown()
            } catch (_: java.net.SocketException) { disconnected.countDown() }
        } else if (offsets.size == 2 && resumeTail.await(12, TimeUnit.SECONDS)) {
            output.write(data, from, data.size - from)
            output.flush()
            bytes.addAndGet(data.size - from)
        } else {
            // A repeat may be prefetched after the tail. Keep those bytes out of this measurement.
            input.read()
        }
    }

    override fun close() {
        resumeTail.countDown()
        server.close()
        current?.close()
        worker.join(2_000)
        check(!worker.isAlive)
    }
}

class ActiveReturnTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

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

    @Test fun loopWhileLoadingResumesAtRangeWithoutBuffering() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".regression.nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val original = app.prefs.all
        val clip = runner.context.assets.open("haru-colors.mp4").use { it.readBytes() }
        val shown = mutableStateOf(true)
        val handle = PlaybackPauseHandle()
        fun report(value: String) = runner.sendStatus(2, Bundle().apply { putString("stream", "ActiveReturn: $value\n") })
        fun surface() = ui.runOnUiThread {
            ui.activity.window.decorView.allViews.filterIsInstance<SurfaceView>().singleOrNull()
                ?.takeIf { it.holder.surface.isValid }
        }
        fun red() = surface()?.let { Color.red(pixel(it)) > 180 } == true
        SlowClip(clip).use { server ->
            val video = Video(Site.R34, UUID.randomUUID().toString(), "Local active return", server.url)
            val item = Detail(video, listOf(Stream(server.url, "180p")))
            var stage = "initial"
            try {
                app.prefs.edit().putBoolean("loop", true).putBoolean("rememberPlaybackProgress", true)
                    .putBoolean("autoplay", true).putFloat("speed", 1f).apply()
                val cold = SystemClock.elapsedRealtime()
                lateinit var nav: NavHostController
                ui.setContent {
                    if (shown.value) MaterialTheme {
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
                    }
                }
                ui.runOnIdle { nav.navigate("detail") }
                ui.waitUntil(10_000) { red() }
                val coldMs = SystemClock.elapsedRealtime() - cold
                stage = "playing"
                ui.waitUntil(5_000) { ui.runOnUiThread {
                    handle.current?.let { it.isPlaying && it.isLoading && it.currentPosition >= 1_000L &&
                        it.bufferedPosition > it.currentPosition + 1_000L } == true
                } }
                val old = requireNotNull(surface())
                val first = ui.runOnIdle { requireNotNull(handle.current) }
                val media = ui.runOnIdle { requireNotNull(first.currentMediaItem) }
                val buffering = AtomicInteger()
                val listener = object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_BUFFERING) buffering.incrementAndGet()
                    }
                }
                val (at, buffered) = ui.runOnIdle {
                    check(first.repeatMode == Player.REPEAT_MODE_ONE && first.isLoading && first.isPlaying)
                    first.addListener(listener)
                    val positions = first.currentPosition to first.bufferedPosition
                    check(nav.popBackStack())
                    positions
                }
                stage = "departure"
                ui.waitUntil(3_000) { surface() == null && ui.runOnUiThread { handle.current == null } }
                check(server.disconnected.await(2, TimeUnit.SECONDS)) { "First response is still open" }
                val pausedAt = ui.runOnIdle {
                    check(!first.playWhenReady && !first.isPlaying && first.playbackState == Player.STATE_READY)
                    first.currentPosition
                }
                val offPage = SystemClock.elapsedRealtime()
                ui.waitUntil(2_000) { SystemClock.elapsedRealtime() - offPage >= 500L }
                check(server.offsets.toList() == listOf(0) && server.bytes.get() == server.split)
                ui.runOnIdle { check(first.currentPosition == pausedAt && pausedAt >= at) }
                stage = "return"
                val spinner = hasTestTag("player-starting-spinner") or hasTestTag("player-buffering")
                var sawSpinner = false
                val start = SystemClock.elapsedRealtime()
                ui.runOnUiThread { nav.navigate("detail") }
                ui.waitUntil(3_000) {
                    if (ui.onAllNodes(spinner, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) sawSpinner = true
                    red()
                }
                val firstMs = SystemClock.elapsedRealtime() - start
                check(surface() !== old)
                val (resumedAt, remaining) = ui.runOnIdle {
                    val second = requireNotNull(handle.current)
                    check(first === second && second.currentMediaItem === media)
                    check(second.playbackState == Player.STATE_READY && second.playWhenReady)
                    check(second.repeatMode == Player.REPEAT_MODE_ONE)
                    second.removeListener(listener)
                    second.currentPosition to second.bufferedPosition
                }
                val extra = server.bytes.get() - server.split
                report("coldMs=$coldMs firstMs=$firstMs loadingAtExit=true positionMs=$at->$pausedAt->$resumedAt " +
                    "bufferMs=$buffered->$remaining firstBytes=${server.split} extraBytes=$extra spinner=$sawSpinner buffering=${buffering.get()}")
                check(resumedAt >= pausedAt && remaining >= buffered && extra == 0)
                check(!sawSpinner && buffering.get() == 0)
                stage = "resume"
                server.resumeTail.countDown()
                ui.waitUntil(4_000) { server.bytes.get() >= clip.size }
                report("resumeOffset=${server.offsets[1]} tailBytes=${server.bytes.get() - server.split}")
                check(server.offsets[1] == server.split && server.bytes.get() == clip.size)
                stage = "blue"
                ui.waitUntil(8_000) { surface()?.let { Color.blue(pixel(it)) > 180 } == true }
            } catch (error: Throwable) {
                report("stage=$stage bytes=${server.bytes.get()} offsets=${server.offsets.take(4)} error=${error.javaClass.simpleName}")
                throw error
            } finally {
                app.prefs.edit().putBoolean("rememberPlaybackProgress", false).apply()
                try {
                    ui.runOnIdle { handle.pause(); shown.value = false }
                    ui.waitForIdle()
                } finally {
                    try { runBlocking { app.store.removeHistory(video) } } finally {
                        app.prefs.edit().apply {
                            for (key in listOf("loop", "autoplay", "rememberPlaybackProgress", "speed")) {
                                when (val saved = original[key]) {
                                    is Boolean -> putBoolean(key, saved)
                                    is Float -> putFloat(key, saved)
                                    else -> remove(key)
                                }
                            }
                        }.apply()
                    }
                }
            }
        }
    }
}
