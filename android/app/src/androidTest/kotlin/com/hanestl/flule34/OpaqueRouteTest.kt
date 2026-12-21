package com.hanestl.flule34

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class OpaqueRouteTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    // High-contrast content in fixed, separate regions makes even partial bleed measurable.
    @Test fun profileToAppearanceDoesNotBlendBothLayers() {
        lateinit var nav: NavHostController
        val dark = mutableStateOf(false)
        ui.setContent {
            nav = rememberNavController()
            val colors = if (dark.value) darkColorScheme(background = Color.Black)
                else lightColorScheme(background = Color.White)
            MaterialTheme(colorScheme = colors) {
                PageHost(nav, "profile", Modifier.size(210.dp).testTag("frame")) {
                    haruPage("profile") { Box(Modifier.fillMaxSize().background(Color.Red)) }
                    haruPage("appearance") {
                        Box(Modifier.fillMaxWidth().fillMaxHeight(.5f).background(Color.Blue))
                    }
                }
            }
        }
        fun frame(): androidx.compose.ui.graphics.PixelMap {
            val node = ui.onNodeWithTag("frame").assertIsDisplayed()
            if (Build.VERSION.SDK_INT >= 26) return node.captureToImage().toPixelMap()
            // PixelCopy(Window) requires API 26. Sample the same frame rectangle on
            // API 24/25 by drawing only that part of the Compose host into a bitmap.
            val target = node.fetchSemanticsNode()
            val host = (target.root as ViewRootForTest).view
            val bounds = target.boundsInRoot
            return ui.runOnIdle {
                val bitmap = Bitmap.createBitmap(bounds.width.toInt(), bounds.height.toInt(), Bitmap.Config.ARGB_8888)
                host.draw(Canvas(bitmap).apply { translate(-bounds.left, -bounds.top) })
                bitmap.asImageBitmap().toPixelMap()
            }
        }
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        var samples = 0
        for (night in listOf(false, true)) {
            ui.runOnUiThread { dark.value = night }
            ui.mainClock.advanceTimeBy(64)
            check(frame().let { it[it.width / 2, it.height * 3 / 4].red > .95f })
            ui.runOnUiThread { nav.navigate("appearance") }
            var visible = 0
            repeat(15) {
                ui.mainClock.advanceTimeByFrame()
                val map = frame()
                val upper = map[map.width / 2, map.height / 4]
                val lower = map[map.width / 2, map.height * 3 / 4]
                if (upper.blue > upper.red + .2f) {
                    visible++
                    samples++
                    check(kotlin.math.abs(lower.red - lower.green) < .03f &&
                        kotlin.math.abs(lower.red - lower.blue) < .03f) { "Old page visible: $lower, frame $it" }
                    check(if (night) lower.red < .05f else lower.red > .95f)
                }
            }
            check(visible >= 8)
            ui.runOnUiThread { check(nav.popBackStack()) }
            ui.mainClock.advanceTimeBy(240)
            check(frame().let { it[it.width / 2, it.height / 4].red > .95f })
        }
        ui.mainClock.autoAdvance = true
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
            putString("stream", "Opaque route: $samples sampled light/dark destination frames\n")
        })
    }
}
