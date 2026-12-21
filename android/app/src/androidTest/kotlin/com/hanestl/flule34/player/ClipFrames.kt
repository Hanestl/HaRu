package com.hanestl.flule34.player

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// haru-colors.mp4 is solid red, then solid blue. Neither a white control nor the
// black background is evidence that the decoder presented the expected frame.
internal class ClipFrames(private val handle: PlaybackPauseHandle) {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val main = Handler(Looper.getMainLooper())
    private var lastScreenRead = 0L
    private var lastView: SurfaceView? = null
    private var lastWidth = 0

    fun red(view: SurfaceView?) = matches(view, red = true)
    fun blue(view: SurfaceView?) = matches(view, red = false)

    private fun matches(view: SurfaceView?, red: Boolean): Boolean {
        if (view == null) return false
        fun expected(pixel: Int) = Color.green(pixel) < 80 && if (red) {
            Color.red(pixel) > 180 && Color.blue(pixel) < 80
        } else {
            Color.blue(pixel) > 180 && Color.red(pixel) < 80
        }

        val visible = Rect()
        val point = IntArray(2)
        var width = 0
        runner.runOnMainSync {
            if (handle.current?.playbackState != Player.STATE_READY || !view.holder.surface.isValid ||
                !view.isShown || !view.hasWindowFocus() || !view.getLocalVisibleRect(visible)) return@runOnMainSync
            // The center is clear of the top/back, side lock and bottom transport controls.
            val x = view.width / 2
            val y = view.height / 2
            if (!visible.contains(x, y)) return@runOnMainSync
            view.getLocationOnScreen(point)
            point[0] += x
            point[1] += y
            width = view.width
        }
        if (width == 0) return false

        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        PixelCopy.request(view, bitmap, { status ->
            result = status
            latch.countDown()
        }, main)
        check(latch.await(3, TimeUnit.SECONDS)) { "No video surface copy completed" }
        val pixel = try {
            if (result == PixelCopy.SUCCESS) bitmap.getPixel(4, 4) else Color.TRANSPARENT
        } finally { bitmap.recycle() }
        if (expected(pixel)) return true
        // During normal playback the opposite frame is a valid sample, not a
        // reason to capture the whole screen while waiting for the color change.
        if (result == PixelCopy.SUCCESS && Color.green(pixel) < 80 &&
            (Color.red(pixel) > 180 || Color.blue(pixel) > 180)) return false

        // A held decoder buffer may not be readable via PixelCopy. Check the actual
        // composed image instead, without changing playback or writing screenshots.
        val now = SystemClock.elapsedRealtime()
        if (view === lastView && width == lastWidth && now - lastScreenRead < 1_000L) return false
        lastView = view
        lastWidth = width
        lastScreenRead = now
        val screen = runner.uiAutomation.takeScreenshot() ?: return false
        val displayed = try {
            val (x, y) = point
            if (x !in 0 until screen.width || y !in 0 until screen.height) return false
            screen.getPixel(x, y)
        } finally { screen.recycle() }
        runner.sendStatus(2, Bundle().apply {
            putString("stream", "ClipFrames: red=$red copyStatus=$result surface=$pixel screen=$displayed\n")
        })
        return expected(displayed)
    }
}
