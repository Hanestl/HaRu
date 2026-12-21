package com.hanestl.flule34

import android.os.Build
import android.view.Window
import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

// The Activity and each full-window dialog have independent decor and cutout flags.
internal fun Window.allowCameraArea() {
    if (Build.VERSION.SDK_INT >= 28) {
        val mode = if (Build.VERSION.SDK_INT >= 30) LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        val params = attributes
        if (params.layoutInDisplayCutoutMode != mode) {
            params.layoutInDisplayCutoutMode = mode
            attributes = params
        }
    }
    if (Build.VERSION.SDK_INT >= 29) isStatusBarContrastEnforced = false
}

@Composable
internal fun MediaDialogWindow() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    DisposableEffect(window) {
        WindowCompat.enableEdgeToEdge(window)
        window.allowCameraArea()
        onDispose { }
    }
    HaruSystemBars(MaterialTheme.colorScheme.background.luminance() < .5f, window)
}

private class MediaViewport(val view: android.view.View) {
    val immersive = mutableStateOf(false)
}

private val LocalViewport = compositionLocalOf<MediaViewport?> { null }

// Keep normal Material insets for navigation and release them only for the video.
// The player overlay then applies its own safe margins without resizing the image.
@Composable
internal fun MediaScaffold(
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val view = LocalView.current
    val viewport = remember(view) { MediaViewport(view) }
    CompositionLocalProvider(LocalViewport provides viewport) {
        Scaffold(bottomBar = bottomBar, snackbarHost = snackbarHost,
            contentWindowInsets = if (viewport.immersive.value) WindowInsets(0, 0, 0, 0)
                else ScaffoldDefaults.contentWindowInsets, content = content)
    }
}

@Composable
internal fun ImmersiveMediaViewport() {
    val viewport = LocalViewport.current ?: return
    // Local video dialogs already lay out their own player. Ignore inherited host state.
    if (viewport.view !== LocalView.current) return
    DisposableEffect(viewport) {
        viewport.immersive.value = true
        onDispose { viewport.immersive.value = false }
    }
}
