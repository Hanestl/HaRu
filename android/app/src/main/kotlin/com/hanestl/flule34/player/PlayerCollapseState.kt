package com.hanestl.flule34.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

internal class PlayerCollapseState(
    initialHeight: Float = 0f,
    private val atTop: () -> Boolean = { true },
) : NestedScrollConnection {
    private var height = initialHeight
    var hiddenPx by mutableFloatStateOf(0f)
        private set
    var composingComment by mutableStateOf(false)
    private var paused = false
    private var fullscreen = false

    fun resize(newHeight: Float) {
        if (newHeight <= 0f || newHeight == height) return
        // Keep the same fraction hidden across window and fullscreen orientation changes.
        hiddenPx = if (height > 0f) (hiddenPx / height) * newHeight else 0f
        height = newHeight
    }

    fun updatePlayback(paused: Boolean, fullscreen: Boolean) {
        this.paused = paused
        this.fullscreen = fullscreen
    }

    private fun consume(y: Float): Offset {
        val delta = y.coerceIn(hiddenPx - height, hiddenPx)
        hiddenPx -= delta
        return Offset(0f, delta)
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || fullscreen || composingComment) return Offset.Zero
        return when {
            available.y < 0f && paused -> consume(available.y)
            // At the top, expand before the comments pull-to-refresh can take the drag.
            available.y > 0f && hiddenPx > 0f && atTop() -> consume(available.y)
            else -> Offset.Zero
        }
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // A drag can reach the top mid-event. Only its unconsumed remainder moves the player.
        if (source != NestedScrollSource.UserInput || fullscreen || composingComment ||
            available.y <= 0f || hiddenPx == 0f || !atTop()) return Offset.Zero
        return consume(available.y)
    }
}
