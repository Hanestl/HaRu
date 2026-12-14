package com.hanestl.flule34.downloads

import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import java.util.UUID
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExternalPlaybackTest {
    @Suppress("DEPRECATION")
    @Test fun onePlusGalleryPlaysSharedDownload() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("haruExternalPlayback") == "true")
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as HaruApp
        check(app.packageName == "com.hanestl.flule34.nativedebug")
        val gallery = "com.oneplus.gallery"
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "haru-${UUID.randomUUID()} #1 %.mp4")
            put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/$PUBLIC_FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            instrumentation.context.assets.open("haru-colors.mp4").use { input ->
                requireNotNull(resolver.openOutputStream(uri)).use { input.copyTo(it) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            val view = requireNotNull(app.externalVideoIntent(uri.toString()))
            check(view.data == uri && view.flags == Intent.FLAG_GRANT_READ_URI_PERMISSION)
            view.setClassName(gallery, "$gallery.VideoPlayerActivity")
            val automation = instrumentation.uiAutomation
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    activity.startActivityForResult(view, 76)
                }
                try {
                    val deadline = SystemClock.elapsedRealtime() + 16_000
                    var red = false
                    var blue = false
                    while (!blue && SystemClock.elapsedRealtime() < deadline) {
                        SystemClock.sleep(350)
                        if (automation.rootInActiveWindow?.packageName?.toString() != gallery) continue
                        val frame = automation.takeScreenshot() ?: continue
                        val pixel = try {
                            frame.getPixel(frame.width / 2, frame.height * 2 / 5)
                        } finally { frame.recycle() }
                        if (Color.red(pixel) > 180 && Color.blue(pixel) < 80) red = true
                        if (red && Color.blue(pixel) > 180 && Color.red(pixel) < 80) blue = true
                    }
                    check(red && blue) { "OnePlus Gallery: red=$red blue=$blue" }
                } finally {
                    scenario.onActivity { it.finishActivity(76) }
                }
            }
        } finally {
            check(resolver.delete(uri, null, null) == 1) { "Test clip cleanup failed" }
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("stream", "OnePlus Gallery: read-only handoff, red to blue and cleanup passed\n")
        })
    }
}
