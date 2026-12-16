package com.hanestl.flule34.feed

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test

class HomeChannelSwipeTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun ruleChipsAreCenteredAsAGroup() {
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    ChannelTabs(homeChannels(Site.R34).map { it.title }, 1, home = Site.R34) {}
                }
            }
        }
        val strip = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
        val first = ui.onNodeWithText(ui.activity.getString(R.string.feed_following)).fetchSemanticsNode().boundsInRoot
        val last = ui.onNodeWithText(ui.activity.getString(R.string.feed_rated)).fetchSemanticsNode().boundsInRoot
        check(abs((first.left - strip.left) - (strip.right - last.right)) < 3f)
    }

    @Test fun quickFiltersCenterWhenTheyFitAndScrollWhenNarrow() {
        val width = mutableStateOf(480.dp)
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Box(Modifier.width(width.value).testTag("ranges")) { HomeRanges(Filters()) {} }
                }
            }
        }
        val strip = ui.onNodeWithTag("ranges").fetchSemanticsNode().boundsInRoot
        val first = ui.onNodeWithText(ui.activity.getString(R.string.feed_orientation))
        val middle = ui.onNodeWithText(ui.activity.getString(R.string.feed_home_duration))
        val last = ui.onNodeWithText(ui.activity.getString(R.string.feed_home_date))
        val left = first.fetchSemanticsNode().boundsInRoot
        val center = middle.fetchSemanticsNode().boundsInRoot
        val right = last.fetchSemanticsNode().boundsInRoot
        check(left.right < center.left && center.right < right.left)
        check(abs((left.left - strip.left) - (strip.right - right.right)) < 3f)
        ui.runOnIdle { width.value = 180.dp }
        first.assertIsDisplayed()
        last.performScrollTo().assertIsDisplayed()
        first.performScrollTo().assertIsDisplayed()
    }

    @Test fun tabColorsFollowDragAndReverseBeforeSelectionCommits() {
        val state = FeedState()
        val channels = listOf("A", "B", "C").map { Channel("path", it, it) }
        ui.setContent {
            MaterialTheme(colorScheme = lightColorScheme(secondaryContainer = Color.Black)) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    HomeChannelPager(state, Site.HANIME, channels, openFilters = {}) {
                        Spacer(Modifier.fillMaxSize())
                    }
                }
            }
        }
        val root = ui.onRoot()
        val start = ui.onNodeWithText("B")
        val end = ui.onNodeWithText("C")
        // Sample the empty leading padding, away from both the label and the outline.
        fun fill(tab: SemanticsNodeInteraction): Float {
            // PixelCopy.request(Window, ...) used by captureToImage starts at API 26.
            if (Build.VERSION.SDK_INT < 26) {
                val bounds = tab.fetchSemanticsNode().boundsInWindow
                return ui.runOnIdle {
                    val image = ui.activity.window.decorView.drawToBitmap()
                    val pixel = image.getPixel((bounds.left + bounds.width / 5).toInt(), bounds.center.y.toInt())
                    android.graphics.Color.red(pixel) / 255f
                }
            }
            val image = tab.captureToImage().toPixelMap()
            return image[image.width / 5, image.height / 2].red
        }
        val selected = fill(start)
        val idle = fill(end)
        root.performTouchInput {
            down(center.copy(x = width * 0.9f))
            moveTo(center.copy(x = width * 0.2f), delayMillis = 200)
        }
        val outgoing = fill(start)
        val incoming = fill(end)
        check(selected < incoming && incoming < outgoing && outgoing < idle)
        start.assertIsSelected()
        root.performTouchInput { moveTo(center.copy(x = width * 0.65f), delayMillis = 200) }
        check(fill(start) < outgoing && fill(end) > incoming)
        root.performTouchInput { up() }
        start.assertIsSelected()
        end.assertIsNotSelected()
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
