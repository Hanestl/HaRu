package com.hanestl.flule34.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.*
import org.junit.Test

class PlayerCollapseStateTest {
    private val state = PlayerCollapseState(96f)
    private fun drag(y: Float) = state.onPostScroll(Offset(0f, y), Offset.Zero, NestedScrollSource.UserInput)

    @Test fun pausedDragCollapsesWithoutTakingScrollFromComments() {
        state.allow(true)
        drag(-95f)
        assertFalse(state.collapsed)
        assertEquals(Offset.Zero, drag(-1f))
        assertTrue(state.collapsed)
        drag(96f)
        assertFalse(state.collapsed)
    }

    @Test fun composingKeepsFoldedPlayerThroughScrollAndViewportChanges() {
        state.allow(true)
        drag(-100f)
        state.composingComment = true
        state.onListAtTop()
        drag(160f)
        state.onPostScroll(Offset.Zero, Offset(0f, 20f), NestedScrollSource.UserInput)
        assertTrue(state.collapsed)
        state.composingComment = false
        assertTrue(state.collapsed)
        state.onListAtTop()
        assertFalse(state.collapsed)
    }

    @Test fun composingDoesNotFoldAnOpenPlayerOrPreventPlaybackExpansion() {
        state.allow(true)
        state.composingComment = true
        drag(-120f)
        assertFalse(state.collapsed)
        state.composingComment = false
        drag(-120f)
        assertTrue(state.collapsed)
        state.composingComment = true
        state.allow(false)
        assertFalse(state.collapsed)
    }

    @Test fun playbackResetsTheDragAndRestoresThePlayer() {
        state.allow(true)
        drag(-100f)
        assertTrue(state.collapsed)
        state.allow(false)
        assertFalse(state.collapsed)
        drag(-200f)
        state.allow(true)
        drag(-1f)
        assertFalse(state.collapsed)
    }

    @Test fun manualExpansionAndViewportChangesCannotCauseBounce() {
        state.allow(true)
        drag(-100f)
        state.expand()
        state.onPostScroll(Offset(0f, -120f), Offset.Zero, NestedScrollSource.SideEffect)
        assertFalse(state.collapsed)
        drag(-100f)
        state.onPostScroll(Offset.Zero, Offset(0f, 1f), NestedScrollSource.UserInput)
        assertFalse(state.collapsed)
    }
}
