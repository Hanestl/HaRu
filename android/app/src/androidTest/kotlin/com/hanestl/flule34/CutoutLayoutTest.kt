package com.hanestl.flule34

import android.os.Build
import android.view.Window
import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import org.junit.Rule
import org.junit.Test

class CutoutLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun activityViewportExtendsUnderCutoutAndRestoresInsets() = verify(false)
    @Test fun queueWindowHasIndependentCutoutPolicyAndInsets() = verify(true)

    private fun verify(dialog: Boolean) {
        val full = mutableStateOf(false)
        var target: Window? = null
        val activity = ui.activity
        ui.runOnIdle {
            activity.enableEdgeToEdge()
            activity.window.allowCameraArea()
        }
        ui.setContent {
            MaterialTheme {
                if (dialog) {
                    Dialog(onDismissRequest = {}, properties = DialogProperties(
                        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                        MediaDialogWindow()
                        val host = LocalView.current.parent as DialogWindowProvider
                        SideEffect { target = host.window }
                        Viewport(full.value)
                    }
                } else {
                    SideEffect { target = activity.window }
                    Viewport(full.value)
                }
            }
        }
        fun bounds(tag: String) = ui.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        ui.waitUntil(5_000) { target?.decorView?.isLaidOut == true }
        val window = ui.runOnIdle {
            val current = checkNotNull(target)
            check((current !== activity.window) == dialog)
            if (Build.VERSION.SDK_INT >= 28) {
                val expected = if (Build.VERSION.SDK_INT >= 30) LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                check(current.attributes.layoutInDisplayCutoutMode == expected)
            }
            if (Build.VERSION.SDK_INT >= 29) check(!current.isStatusBarContrastEnforced)
            current
        }
        val normal = bounds("viewport-content")
        val root = bounds("viewport-window")
        ui.runOnIdle {
            check(root.width == window.decorView.width.toFloat() && root.height == window.decorView.height.toFloat())
            full.value = true
        }
        check(bounds("viewport-content") == root)
        check(bounds("viewport-controls") == normal)
        ui.runOnIdle { full.value = false }
        check(bounds("viewport-content") == normal)
    }

    @Composable private fun Viewport(full: Boolean) {
        Box(Modifier.fillMaxSize().testTag("viewport-window")) {
            MediaScaffold { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).testTag("viewport-content")) {
                    if (full) {
                        ImmersiveMediaViewport()
                        Box(Modifier.fillMaxSize().safeDrawingPadding().testTag("viewport-controls"))
                    }
                }
            }
        }
    }
}
