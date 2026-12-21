package com.hanestl.flule34

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.account.Shelf
import com.hanestl.flule34.account.ShelfVideoGrid
import com.hanestl.flule34.storage.LocalVideoGrid
import com.hanestl.flule34.storage.storageId
import com.hanestl.flule34.translate.Options
import com.hanestl.flule34.translate.Translations
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoMasonryTest {
    private val ui = createAndroidComposeRule<ComponentActivity>()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
    private val videos = listOf(
        Video(Site.R34, "grid-1", "One\ntwo\nthree\nfour\nfive\nsix\nseven\neight", ""),
        Video(Site.R34, "grid-2", "Short", ""),
        Video(Site.R34, "grid-3", "Third", ""),
    )

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        private lateinit var saved: Options
        override fun before() {
            val options = Translations.get(app).options
            saved = options.value
            options.value = saved.copy(automatic = emptySet())
        }
        override fun after() { Translations.get(app).options.value = saved }
    }).around(ui)

    @Test fun websiteAndLocalCardsPackUnderTheShorterTitle() {
        val local = mutableStateOf(false)
        var opened: Video? = null
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MaterialTheme {
                    val footer: @Composable () -> Unit = {
                        Spacer(Modifier.fillMaxWidth().height(12.dp).testTag("tail"))
                    }
                    Box(Modifier.size(320.dp, 540.dp)) {
                        if (local.value) {
                            LocalVideoGrid(videos, 2, false, false, { opened = it }, footer = footer, remove = {})
                        } else {
                            ShelfVideoGrid(videos, 2, false, false, Shelf.HISTORY,
                                { opened = it }, {}, {}, null, footer = footer)
                        }
                    }
                }
            }
        }
        repeat(2) { pass ->
            val first = ui.onNodeWithText(videos.first().title).fetchSemanticsNode().boundsInRoot
            val short = ui.onNodeWithText("Short").fetchSemanticsNode().boundsInRoot
            val third = ui.onNodeWithText("Third").fetchSemanticsNode().boundsInRoot
            val tail = ui.onNodeWithTag("tail").fetchSemanticsNode().boundsInRoot
            check(short.left == third.left && first.left != third.left)
            val covers = ui.onAllNodesWithTag("feed-cover").fetchSemanticsNodes().map { it.boundsInRoot }
            val lower = covers.maxBy { it.top }
            check(lower.top > short.bottom && lower.top < first.bottom)
            check(tail.top >= maxOf(first.bottom, third.bottom) && tail.width > 2 * lower.width)
            ui.onNodeWithText("Third").performClick()
            ui.runOnIdle {
                check(opened == videos.last())
                opened = null
                if (pass == 0) local.value = true
            }
        }
    }

    @Test fun mixedSiteKeysAndScrollAnchorSurviveAppendingAndSwitchingColumns() {
        val items = List(80) { index ->
            Video(if (index % 2 == 0) Site.R34 else Site.HANIME, "${index / 2}", "", "")
        }
        val columns = mutableIntStateOf(2)
        val count = mutableIntStateOf(60)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                val state = rememberLazyStaggeredGridState()
                VideoMasonry(items.take(count.intValue), columns.intValue, Modifier.size(300.dp, 240.dp), state) { video, _ ->
                    Spacer(Modifier.fillMaxWidth().height(76.dp).testTag(video.storageId))
                }
            }
        }
        val anchor = ui.onNodeWithTag(items[20].storageId)
        val otherSite = ui.onNodeWithTag(items[21].storageId)
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        val before = anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        check(before.left != otherSite.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left)
        ui.runOnIdle { count.intValue = 80 }
        check(anchor.fetchSemanticsNode().boundsInRoot == before)
        ui.runOnIdle { columns.intValue = 1 }
        val wide = anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        check(wide.width > before.width && otherSite.fetchSemanticsNode().boundsInRoot.top >= wide.bottom)
        ui.onNodeWithContentDescription(app.getString(R.string.feed_top)).performClick()
        ui.onNodeWithTag(items.first().storageId).assertIsDisplayed()
    }
}
