package com.hanestl.flule34.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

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
    private var flingVelocityY = 0f

    fun resize(newHeight: Float) {
        if (newHeight <= 0f || newHeight == height) return
        // Keep the same fraction hidden across window and fullscreen orientation changes.
        hiddenPx = if (height > 0f) (hiddenPx / height) * newHeight else 0f
        height = newHeight
    }

    fun updatePlayback(paused: Boolean, fullscreen: Boolean) {
        this.paused = paused
        this.fullscreen = fullscreen
        // Playback events can repeat during a fling. Only folding requires a pause.
        if (!canFling(flingVelocityY)) flingVelocityY = 0f
    }

    private fun canFling(y: Float) = !fullscreen && !composingComment &&
        (paused || (y > 0f && hiddenPx > 0f))

    // Let the list drive a single decay. Its per-frame deltas are SideEffect, as are
    // unrelated programmatic scrolls, so only accept them during a vertical fling.
    override suspend fun onPreFling(available: Velocity): Velocity {
        flingVelocityY = if (canFling(available.y)) available.y else 0f
        return Velocity.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        flingVelocityY = 0f
        return Velocity.Zero
    }

    private fun accepts(source: NestedScrollSource, y: Float): Boolean {
        if (fullscreen || composingComment) return false
        return source == NestedScrollSource.UserInput ||
            (source == NestedScrollSource.SideEffect && flingVelocityY * y > 0f)
    }

    private fun consume(y: Float): Offset {
        val delta = y.coerceIn(hiddenPx - height, hiddenPx)
        hiddenPx -= delta
        return Offset(0f, delta)
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && available.y != 0f) flingVelocityY = 0f
        if (!accepts(source, available.y)) return Offset.Zero
        return when {
            available.y < 0f && paused -> consume(available.y)
            // At the top, expand before the comments pull-to-refresh can take the drag.
            available.y > 0f && hiddenPx > 0f && atTop() -> consume(available.y)
            else -> Offset.Zero
        }
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // A drag or fling can reach the top mid-frame. Only its remainder moves the player.
        if (!accepts(source, available.y) || available.y <= 0f || hiddenPx == 0f || !atTop()) return Offset.Zero
        return consume(available.y)
    }
}
