package com.hanestl.flule34.player

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.allViews
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Detail
import com.hanestl.flule34.DetailBody
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class FullscreenSurfaceTest {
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

    @Test fun videoSurfaceSurvivesLandscapeRoundTrip() {
        val app = ui.activity.application as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val before = ui.runOnIdle { ui.activity.requestedOrientation }
        val settings = app.prefs.all
        val file = File.createTempFile("surface-", ".mp4", app.cacheDir)
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Offline H264", file.toURI().toString())
        val detail = Detail(video, listOf(Stream(file.path, "180p")))
        val handle = PlaybackPauseHandle()
        var destroyed = 0
        val monitor = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) { destroyed++ }
        }
        fun surface() = ui.activity.window.decorView.allViews.filterIsInstance<SurfaceView>().single()
        fun awaitMode(tag: String, orientation: Int) {
            ui.waitUntil(10_000) {
                app.resources.configuration.orientation == orientation && ui.onNodeWithTag(tag).isDisplayed()
            }
        }
        fun red() = Color.red(pixel(ui.runOnUiThread { surface() })) > 180
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("haru-colors.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            app.prefs.edit().putString("fullscreenOrientation", "landscape").putBoolean("autoplay", false)
                .putBoolean("rememberPlaybackProgress", false).apply()
            ui.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            ui.waitUntil(10_000) { app.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
            ui.setContent {
                MaterialTheme { DetailBody(detail, rememberLazyListState(), playback = handle) {} }
            }
            ui.waitUntil(10_000) { ui.runOnUiThread { handle.current?.playbackState == Player.STATE_READY } }
            val original = ui.runOnIdle { surface().also { it.holder.addCallback(monitor) } }
            ui.waitUntil(5_000) { red() }
            val player = ui.runOnIdle { requireNotNull(handle.current) }
            val media = ui.runOnIdle { requireNotNull(player.currentMediaItem) }
            val full = ui.onNodeWithContentDescription(app.getString(R.string.player_full))
            repeat(2) { round ->
                // Verify a held frame and a moving stream. Slow the second lap to keep it in
                // the red portion of this short fixture even when the device rotates slowly.
                if (round == 1) ui.runOnIdle { player.setPlaybackSpeed(.25f); player.play() }
                full.performClick()
                awaitMode("fullscreen-gestures", Configuration.ORIENTATION_LANDSCAPE)
                ui.runOnIdle { assertSame(original, surface()) }
                check(red()) { "Frame lost on entry (round $round)" }
                ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                awaitMode("inline-gestures", Configuration.ORIENTATION_PORTRAIT)
                ui.runOnIdle {
                    assertSame(original, surface())
                    assertSame(player, handle.current)
                    assertSame(media, player.currentMediaItem)
                    assertEquals(0, destroyed)
                    assertEquals(round == 1, player.playWhenReady)
                    assertEquals(Player.STATE_READY, player.playbackState)
                }
                check(red()) { "Frame lost on return (round $round)" }
            }
            // The bundled clip changes from red to blue. Verify fresh frames on the same output.
            ui.runOnIdle { player.setPlaybackSpeed(1f); player.seekTo(7_000); player.play() }
            ui.waitUntil(5_000) { Color.blue(pixel(original)) > 180 }
            ui.runOnIdle { original.holder.removeCallback(monitor) }
        } finally {
            ui.runOnIdle { handle.pause(); ui.activity.requestedOrientation = before }
            app.prefs.edit().apply {
                for (key in listOf("fullscreenOrientation", "autoplay", "rememberPlaybackProgress")) {
                    when (val value = settings[key]) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        else -> remove(key)
                    }
                }
            }.apply()
            file.delete()
        }
    }
}
