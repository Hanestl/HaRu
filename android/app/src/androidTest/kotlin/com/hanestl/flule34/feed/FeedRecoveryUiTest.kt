package com.hanestl.flule34.feed

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.account.CollectionItem
import com.hanestl.flule34.account.Profile
import com.hanestl.flule34.network.VerificationRequired
import org.junit.Rule
import org.junit.Test

class FeedRecoveryUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun longListRefreshErrorIsVisibleAndVerificationKeepsTheGridAnchor() {
        val rows = (1..64).map { Video(Site.R34, "$it", "Fixture $it", "") }
        val listing = Listing(Site.R34, null, "", Filters(), "/members/765/")
        val timeline = Timeline(disk = null).apply { acceptIdlePage(rows) }
        val state = FeedState(disk = null)
        val calls = mutableListOf<Int>()
        ui.setContent {
            MaterialTheme {
                VideoTimeline(app(), state, Site.R34, emptyList(), listing, timeline, {},
                    columns = 2, hidden = true, preview = false, prefetch = false,
                    onVerify = { timeline.retryAfterVerification().invoke() },
                    fetch = { page ->
                        calls += page
                        if (calls.size == 1) throw VerificationRequired(Site.R34.base)
                        rows
                    })
            }
        }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        val anchor = ui.runOnIdle {
            val index = timeline.grid.firstVisibleItemIndex
            check(index > 0)
            timeline.request(true)
            index
        }
        ui.waitUntil(5000) { timeline.failed == 1 }
        ui.onNodeWithText(ui.activity.getString(R.string.feed_previous_content)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.feed_retry)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.feed_verify)).assertIsDisplayed().performClick()
        ui.waitUntil(5000) { calls.size == 2 && !timeline.busy }
        ui.onNodeWithText(ui.activity.getString(R.string.feed_previous_content)).assertDoesNotExist()
        ui.runOnIdle {
            check(calls == listOf(1, 1))
            check(timeline.grid.firstVisibleItemIndex == anchor)
            check(timeline.videos == rows && state.verificationRevision == 0)
        }
    }

    @Test fun uploaderSignOutDropsFollowStateAndANewSessionStartsAtPageOne() {
        val active = mutableStateOf(true)
        val calls = mutableListOf<Int>()
        val uploader = Uploader("765", "Fixture", "", false)
        ui.setContent {
            MaterialTheme {
                UploaderScreen(uploader, {}, {}, loadProfile = { Profile("765", "Fixture profile") },
                    loadVideos = { emptyList() }, sessionActive = { active.value }, loadFollowing = { page ->
                        calls += page
                        if (calls.size == 1) listOf(CollectionItem("765", "Fixture", "/members/765/")) else emptyList()
                    })
            }
        }
        val unsubscribe = ui.onNodeWithContentDescription(
            ui.activity.getString(R.string.account_unfollow) + "，" + uploader.name
        )
        val follow = ui.activity.getString(R.string.account_follow)
        ui.waitUntil(5000) { unsubscribe.isDisplayed() }
        unsubscribe.assertIsEnabled().assertHasClickAction()
        ui.runOnIdle { active.value = false }
        unsubscribe.assertDoesNotExist()
        ui.onNodeWithText(follow).assertIsDisplayed()
        ui.runOnIdle { active.value = true }
        ui.waitUntil(5000) { calls.size == 2 }
        ui.onNodeWithText(follow).assertIsDisplayed()
        unsubscribe.assertDoesNotExist()
        ui.runOnIdle { check(calls == listOf(1, 1)) }
    }
}
