package com.hanestl.flule34.player

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PlayerCollapseFlingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun shortFlickCarriesThroughPlayerAndListInBothDirections() {
        lateinit var list: LazyListState
        val heightPx = with(ui.density) { 144.dp.toPx() }
        val player = PlayerCollapseState(heightPx) { !list.canScrollBackward }
        player.updatePlayback(paused = true, fullscreen = false)
        ui.setContent {
            list = rememberLazyListState()
            HorizontalPager(rememberPagerState { 2 }, Modifier.fillMaxSize().nestedScroll(player)) { page ->
                if (page == 0) {
                    LazyColumn(Modifier.fillMaxSize().testTag("overview"), state = list) {
                        items(100) { Spacer(Modifier.fillMaxWidth().height(48.dp)) }
                    }
                }
            }
        }
        val overview = ui.onNodeWithTag("overview")
        // The drag alone cannot fold the player or, on the way back, even reach row zero.
        overview.performTouchInput { swipe(center, center.copy(y = center.y - 72.dp.toPx()), 48) }
        ui.runOnIdle {
            assertEquals(heightPx, player.hiddenPx, .01f)
            assertTrue(list.canScrollBackward)
        }
        overview.performScrollToIndex(2)
        ui.runOnIdle { assertEquals(heightPx, player.hiddenPx, .01f) }
        overview.performTouchInput { swipe(center, center.copy(y = center.y + 72.dp.toPx()), 48) }
        ui.runOnIdle {
            assertFalse(list.canScrollBackward)
            assertEquals(0f, player.hiddenPx, .01f)
        }
    }
}
