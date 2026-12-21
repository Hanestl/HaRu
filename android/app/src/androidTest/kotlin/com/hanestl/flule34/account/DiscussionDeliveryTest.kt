package com.hanestl.flule34.account

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.prepareLegacyFocusRoot
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DiscussionDeliveryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private val video = Video(Site.HANIME, "offline", "Sample", "")

    @Before fun prepareFocus() {
        // Mirror MainActivity so clearing the draft cannot refocus it on pre-28 devices.
        ui.activityRule.scenario.onActivity { it.prepareLegacyFocusRoot() }
    }

    @Test fun deliveredCommentWithEmptyListRetriesTheReadOnly() {
        var writes = 0
        var reads = 0
        ui.setContent {
            MaterialTheme {
                Comments(accountApi(video.site), video, emptyList(), rememberLazyListState(), owner = "offline",
                    sessionActive = { true }, send = { writes++ }) { parent ->
                    check(parent == null)
                    if (++reads == 1) rejected()
                    listOf(Comment("7", "Guest", "Published", "", ""))
                }
            }
        }
        ui.onNode(hasSetTextAction()).performTextInput("Draft")
        val send = ui.onNodeWithContentDescription(label(R.string.account_send))
        send.performClick()
        ui.onNodeWithText(label(R.string.discussion_sent_refresh_failed)).assertIsDisplayed()
        ui.onNodeWithText(label(R.string.discussion_empty)).assertDoesNotExist()
        send.assertIsNotEnabled()
        // The centered retry button moves while the IME closes after sending.
        ui.onNodeWithText(label(R.string.account_retry)).assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { check(it()) }
        val published = ui.onNodeWithText("Published")
        ui.waitUntil(5000) { published.isDisplayed() }
        published.assertIsDisplayed()
        ui.runOnIdle { check(writes == 1 && reads == 2) }
    }

    @Test fun uncertainDeliveryRetainsDraftAndDoesNotResendOnRefresh() {
        var writes = 0
        var reads = 0
        ui.setContent {
            MaterialTheme {
                Comments(accountApi(video.site), video, emptyList(), rememberLazyListState(), owner = "offline",
                    sessionActive = { true }, send = { writes++; rejected() }) {
                    reads++
                    emptyList()
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("Draft")
        ui.onNodeWithContentDescription(label(R.string.account_send)).performClick()
        ui.onNodeWithText(label(R.string.discussion_send_unconfirmed)).assertExists()
        ui.onNodeWithText(label(R.string.account_refresh)).performClick()
        field.assertTextContains("Draft")
        ui.runOnIdle { check(writes == 1 && reads == 1) }
    }

    @Test fun longThreadComposesOnlyVisibleReplies() {
        val row = Comment("root", "Guest", "Root", "", "", replies = 200)
        val children = List(200) { row.copy(id = if (it % 2 == 0) "" else "7", text = "Reply $it", replies = 0) }
        ui.setContent {
            MaterialTheme {
                Comments(accountApi(video.site), video, listOf(row), rememberLazyListState(),
                    sessionActive = { false }) { children }
            }
        }
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        ui.onNodeWithText(resources.getQuantityString(R.plurals.account_replies, 200, 200)).performClick()
        ui.onNodeWithText("Reply 0").assertExists()
        ui.onNodeWithText("Reply 199").assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(200)
        ui.onNodeWithText("Reply 199").assertIsDisplayed()
    }
}
