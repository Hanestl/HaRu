package com.hanestl.flule34.feed

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.app
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.translate.LocalSuggestions
import com.hanestl.flule34.translate.TagSuggestion
import org.junit.Rule
import org.junit.Test

class ReverseSearchUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun imeSubmitsTranslatedCategoryWithoutOverwritingDraftOrFilters() {
        val state = FeedState().apply { search = true; searchFilters = Filters().set("flag1", "2109") }
        val seen = mutableListOf<String>()
        ui.setContent {
            MaterialTheme {
                val focus = LocalFocusManager.current
                val timeline = state.searchTimeline
                Column(Modifier.fillMaxSize()) {
                    SearchHeader(state, Site.R34, state.searchFilters, {}, {},
                        { if (state.commitSearch(it)) focus.clearFocus() }) { draft ->
                        SearchAutocomplete(app(), state, Site.R34, draft, {}, {}, {}, {},
                            local = { LocalSuggestions(categories = listOf(TagSuggestion("Eclipse", "日食"))) },
                            fetch = { emptyList() })
                    }
                    if (state.query.isNotBlank()) {
                        LaunchedEffect(timeline) {
                            val listing = Listing(Site.R34, null, state.query, state.searchFilters, "")
                            timeline.loadPage(1, false) { page ->
                                listing.loadFeedResult(page, { emptyList() }, timeline.reverseSearch, { listOf("Eclipse") }) { site, text, _, params ->
                                    check(params["flag1"] == "2109")
                                    seen += text
                                    FeedPage(if (text == "Eclipse") listOf(Video(site, "44", "Returned video", "")) else emptyList())
                                }
                            }
                        }
                        timeline.videos.forEach { Text(it.title) }
                    }
                }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.performClick().performTextReplacement("日食")
        ui.waitUntil(5000) { ui.onAllNodesWithText("日食 · Eclipse").fetchSemanticsNodes().isNotEmpty() }
        input.performImeAction()
        ui.onNodeWithText("Returned video").assertIsDisplayed()
        input.assertTextContains("日食")
        ui.runOnIdle { check(state.query == "日食" && seen == listOf("日食", "Eclipse")) }
    }
}
