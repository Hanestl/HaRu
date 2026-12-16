package com.hanestl.flule34.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.*
import org.junit.Test

class PlayerCollapseStateTest {
    private var atTop = true
    private val state = PlayerCollapseState(240f) { atTop }
    private val input = NestedScrollSource.UserInput
    private fun drag(y: Float) = state.onPreScroll(Offset(0f, y), input).y
    private fun expectHidden(px: Float) = assertEquals(px, state.hiddenPx, .001f)

    @Test fun pausedDragConsumesOnlyVisibleHeightAndLeavesHorizontalScrollingAlone() {
        state.updatePlayback(paused = true, fullscreen = false)
        assertEquals(Offset.Zero, state.onPreScroll(Offset(50f, 0f), input))
        assertEquals(Offset(0f, -65.5f), state.onPreScroll(Offset(15f, -65.5f), input))
        expectHidden(65.5f)
        assertEquals(-174.5f, drag(-300f), 0f)
        expectHidden(240f)
        assertEquals(0f, drag(-10f), 0f)
    }

    @Test fun switchingListsAndReturningToTopDoNotExpandUntilThereIsPullRemaining() {
        state.updatePlayback(paused = true, fullscreen = false)
        drag(-240f)
        atTop = false
        assertEquals(0f, drag(100f), 0f)
        assertEquals(Offset.Zero, state.onPostScroll(Offset(0f, 100f), Offset.Zero, input))
        atTop = true
        state.onPostScroll(Offset(0f, 30f), Offset.Zero, input)
        expectHidden(240f)
        atTop = false
        assertEquals(0f, drag(60f), 0f)
        atTop = true
        val remaining = Offset(0f, 20f)
        assertEquals(remaining, state.onPostScroll(Offset(0f, 40f), remaining, input))
        expectHidden(220f)
        assertEquals(220f, drag(300f), 0f)
        expectHidden(0f)
    }

    @Test fun pauseAndPlayKeepOffsetButOnlyPausedPlayerCanFold() {
        state.updatePlayback(paused = true, fullscreen = false)
        drag(-128f)
        state.updatePlayback(paused = false, fullscreen = false)
        expectHidden(128f)
        assertEquals(0f, drag(-50f), 0f)
        assertEquals(30f, drag(30f), 0f)
        state.updatePlayback(paused = true, fullscreen = false)
        expectHidden(98f)
        drag(-20f)
        expectHidden(118f)
    }

    @Test fun fullscreenPreservesFoldFractionWhileResizingAndIgnoresGestures() {
        state.updatePlayback(paused = true, fullscreen = false)
        drag(-60f)
        state.updatePlayback(paused = true, fullscreen = true)
        state.resize(480f)
        drag(-40f)
        state.onPostScroll(Offset.Zero, Offset(0f, 70f), input)
        expectHidden(120f)
        state.resize(240f)
        state.updatePlayback(paused = true, fullscreen = false)
        expectHidden(60f)
    }

    @Test fun editingCommentsAndProgrammaticScrollLeaveHeightAlone() {
        state.updatePlayback(paused = true, fullscreen = false)
        drag(-120f)
        state.composingComment = true
        drag(-50f)
        state.onPostScroll(Offset.Zero, Offset(0f, 25f), input)
        expectHidden(120f)
        state.composingComment = false
        state.onPreScroll(Offset(0f, -120f), NestedScrollSource.SideEffect)
        state.onPostScroll(Offset.Zero, Offset(0f, 20f), NestedScrollSource.SideEffect)
        expectHidden(120f)
    }
}
