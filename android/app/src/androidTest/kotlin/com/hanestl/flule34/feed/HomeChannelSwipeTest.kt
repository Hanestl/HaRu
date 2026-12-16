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

    @Test fun interruptedTabAnimationRestoresTheChosenFilterAndCachedPage() {
        val channels = listOf("A", "B", "C").map { Channel("path", it, it) }
        val state = FeedState()
        state.filters = Filters().set("duration_from", "60")
        state.updateFilters(2, Filters().set("duration_from", "300"))
        val cached = state.timeline(Listing(Site.R34, channels[1], "", state.filters, ""))
        ui.setContent {
            MaterialTheme {
                HomeChannelPager(state, Site.R34, channels, openFilters = {}) { listing ->
                    val page = state.timeline(listing)
                    val tag = if (page === cached) "cached" else "other"
                    Box(Modifier.fillMaxSize().testTag("$tag-${listing.filters.fields["duration_from"]}"))
                }
            }
        }
        ui.onNodeWithTag("cached-60").assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        try {
            ui.onNodeWithText("C").performClick()
            ui.mainClock.advanceTimeBy(48)
            ui.onNodeWithText("B").performClick()
        } finally {
            ui.mainClock.autoAdvance = true
        }
        ui.onNodeWithText("B").assertIsSelected()
        ui.onNodeWithTag("cached-60").assertIsDisplayed()
        ui.onNodeWithText("C").performClick().assertIsSelected()
        ui.onNodeWithTag("other-300").assertIsDisplayed()
        ui.onNodeWithText("B").performClick().assertIsSelected()
        ui.onNodeWithTag("cached-60").assertIsDisplayed()
    }

    private fun checkSwipes(site: Site) {
        val state = FeedState()
        val scroll = mutableMapOf<Int, ScrollState>()
        var taps = 0
        ui.setContent {
            MaterialTheme {
                val channels = homeChannels(site)
                HomeChannelPager(state, site, channels, openFilters = {}) { listing ->
                    val page = channels.indexOf(requireNotNull(listing.channel))
                    Box(Modifier.fillMaxSize().testTag("body-$page")) {
                        Column(Modifier.verticalScroll(scroll.getOrPut(page) { ScrollState(0) })) {
                            Spacer(Modifier.fillMaxWidth().height(3000.dp).clickable { taps++ })
                        }
                    }
                }
            }
        }
        fun page(index: Int) = ui.onNodeWithTag("body-$index")
        val body = page(1)
        body.performTouchInput { click() }
        body.performTouchInput { swipe(center, center.copy(x = center.x + 16.dp.toPx())) }
        body.performTouchInput {
            swipe(center, center.copy(x = center.x - 64.dp.toPx(), y = center.y - 120.dp.toPx()))
        }
        val offset = ui.runOnIdle { scroll.getValue(1).value.also { check(it > 0 && state.index == 1 && taps == 1) } }
        body.performTouchInput {
            down(center.copy(x = width * 0.9f))
            moveTo(center.copy(x = width * 0.25f), delayMillis = 200)
        }
        // The neighbouring page must follow the finger before release, without committing a selection.
        val left = body.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val right = page(2).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        check(left.center.x < right.center.x && state.index == 1)
        body.performTouchInput { up() }
        ui.runOnIdle { check(state.index == 2 && state.channelPending == (site == Site.HANIME)) }
        page(2).performTouchInput { swipeRight() }
        ui.runOnIdle { check(state.index == 1 && scroll.getValue(1).value == offset) }
        body.performTouchInput { swipeRight() }
        page(0).performTouchInput { swipeRight() }
        ui.runOnIdle { check(state.index == 0 && taps == 1) }
        page(0).performTouchInput { swipeLeft() }
        ui.runOnIdle { check(state.index == 1) }
    }
}
