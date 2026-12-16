package com.hanestl.flule34.feed

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.Site
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test

class HomeChannelSwipeTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun ruleChipsAreCenteredAsAGroup() {
        ui.setContent {
            MaterialTheme {
                ChannelTabs(listOf("A", "B", "C", "D"), 1, home = Site.R34) {}
            }
        }
        val strip = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
        val first = ui.onNodeWithText("A").fetchSemanticsNode().boundsInRoot
        val last = ui.onNodeWithText("D").fetchSemanticsNode().boundsInRoot
        check(abs((first.left - strip.left) - (strip.right - last.right)) < 3f)
    }

    @Test fun ruleHomeSwipes() = checkSwipes(Site.R34)
    @Test fun hanimeHomeSwipes() = checkSwipes(Site.HANIME)

    private fun checkSwipes(site: Site) {
        val state = FeedState()
        val scroll = ScrollState(0)
        var taps = 0
        ui.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    val channels = homeChannels(site)
                    HomeHeader(state, site, channels) {}
                    Box(Modifier.fillMaxSize().testTag("body").homeChannelSwipes(state, site, channels.size)) {
                        Column(Modifier.verticalScroll(scroll)) {
                            Spacer(Modifier.fillMaxWidth().height(3000.dp).clickable { taps++ })
                        }
                    }
                }
            }
        }
        val body = ui.onNodeWithTag("body")
        body.performTouchInput { click() }
        body.performTouchInput { swipe(center, center.copy(x = center.x + 16.dp.toPx())) }
        body.performTouchInput {
            swipe(center, center.copy(x = center.x - 64.dp.toPx(), y = center.y - 120.dp.toPx()))
        }
        ui.runOnIdle { check(scroll.value > 0 && state.index == 1 && taps == 1) }
        body.performTouchInput { swipeLeft() }
        ui.runOnIdle { check(state.index == 2 && state.channelPending == (site == Site.HANIME)) }
        body.performTouchInput { swipeRight() }
        ui.runOnIdle { check(state.index == 1) }
        body.performTouchInput { swipeRight() }
        body.performTouchInput { swipeRight() }
        ui.runOnIdle { check(state.index == 0 && taps == 1) }
        body.performTouchInput { swipeLeft() }
        ui.runOnIdle { check(state.index == 1) }
    }
}
