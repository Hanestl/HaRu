package com.hanestl.flule34.account

import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Detail
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.feed.VideoActions
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

class InteractionRecoveryTest {
    @get:Rule val ui = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun label(id: Int) = instrumentation.targetContext.getString(id)

    @Test fun shelfFavoriteKeepsVisibleRetryUntilDetailActionsLoad() {
        val video = Video(Site.R34, "42", "Offline", "")
        val cache = R34Favorites()
        cache.listed("test", cache.session("test"), listOf(video))
        var reads = 0
        ui.setContent {
            MaterialTheme {
                DetailInteractions(Detail(video, emptyList()), {},
                    cached = { item, _ -> cache.cached("test", item.id) },
                    fetch = { item ->
                        cache.load(item.id, { "test" }) {
                            if (++reads == 1) rejected()
                            Actions(targets = listOf(FollowTarget("model", "1", "One", "/models/one/")))
                        }
                    }) { actions, _, _, _, _ -> Column { actions() } }
            }
        }
        val favorite = ui.onNodeWithText(label(R.string.detail_action_favorited))
        val lists = ui.onNodeWithText(label(R.string.account_lists))
        val retry = ui.onNodeWithText(label(R.string.account_retry))
        favorite.assertIsEnabled()
        lists.assertDoesNotExist()
        retry.assertIsDisplayed().performClick()
        retry.assertDoesNotExist()
        favorite.assertIsEnabled()
        lists.assertIsEnabled()
        ui.onNodeWithText(label(R.string.account_follow)).assertIsEnabled()
        ui.runOnIdle { check(reads == 2) }
    }

    @Test fun cardDismissesDuringRead() = cardMenu(pendingRead = true)
    @Test fun cardWaitsForFavoriteBeforeClosing() = cardMenu()
    @Test fun cardUnlocksAfterFavoriteFailure() = cardMenu(fail = true)

    private fun cardMenu(pendingRead: Boolean = false, fail: Boolean = false) {
        val gate = CompletableDeferred<Unit>()
        var open by mutableStateOf(true)
        var writes = 0
        var saved = false
        val video = Video(Site.R34, "42", "Offline", "")
        ui.setContent {
            if (open) MaterialTheme {
                VideoActions(video, {}, loadDetail = { _, item -> Detail(item, emptyList()) }, signedIn = true,
                    fetch = { if (pendingRead) gate.await(); Actions() },
                    favorite = { item, enabled ->
                        check(item == video && enabled)
                        writes++
                        gate.await()
                        if (fail) rejected()
                        saved = true
                    }) { open = false }
            }
        }
        val share = ui.onNodeWithText(label(R.string.haru_share))
        share.assertIsEnabled()
        if (pendingRead) {
            ui.onNodeWithText(label(R.string.card_favorite_loading)).assertExists()
        } else {
            ui.onNodeWithText(label(R.string.account_favorites)).performClick()
            share.assertIsNotEnabled()
            ui.onNodeWithText(label(R.string.vdetail_local)).assertIsNotEnabled()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            share.assertIsDisplayed()
            ui.runOnIdle { check(open && writes == 1 && !saved); gate.complete(Unit) }
            if (fail) {
                ui.onNodeWithText(label(R.string.account_failure)).assertExists()
                share.assertIsEnabled()
            }
        }
        if (pendingRead || fail) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5000) { !open }
        ui.runOnIdle {
            check(saved == (!pendingRead && !fail))
            check(writes == if (pendingRead) 0 else 1)
        }
    }

    @Test fun expiredReplyReturnsOnlyToOriginalOwnerAndIsNeverResentAutomatically() {
        var owner by mutableStateOf<String?>("first")
        var revision by mutableIntStateOf(0)
        val video = Video(Site.HANIME, "42", "Offline", "")
        val row = Comment("7", "Author", "Body", "", "")
        val attempts = mutableListOf<DiscussionDraft>()
        val restoration = StateRestorationTester(ui)
        restoration.setContent {
            MaterialTheme {
                Comments(accountApi(video.site), video, listOf(row), rememberLazyListState(),
                    owner = owner, sessionActive = { owner != null }, revision = revision, send = { draft ->
                        attempts.add(draft)
                        owner = null
                        requireLogin()
                    }) { error("Unexpected fetch") }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        val send = ui.onNodeWithContentDescription(label(R.string.account_send))
        val cancel = ui.onNodeWithContentDescription(label(R.string.discussion_cancel_reply))
        ui.onNodeWithText(label(R.string.account_reply)).performClick()
        field.performTextInput("Unsent")
        send.performClick()
        field.assertDoesNotExist()
        cancel.assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        ui.runOnIdle { owner = "first"; revision++ }
        field.assertTextContains("Unsent")
        cancel.assertExists()
        ui.runOnIdle { check(attempts.single().reply?.target?.id == row.id) }
        send.performClick()
        field.assertDoesNotExist()
        ui.runOnIdle { owner = "second"; revision++ }
        send.assertIsNotEnabled()
        cancel.assertDoesNotExist()
        ui.onNodeWithText("Unsent").assertDoesNotExist()
        ui.runOnIdle { check(attempts.size == 2) }
    }

    @Test fun createdPlaylistOffersNoStaleToggleUntilMembershipRefreshFinishes() {
        val playlist = CollectionItem("7", "Offline playlist", "/list/7")
        var selected by mutableStateOf<Set<String>?>(null)
        ui.setContent {
            MaterialTheme {
                val tasks = rememberTasks()
                val pages = rememberShelfPages(tasks) { Page(items = listOf(playlist)) }
                PlaylistMembershipDialog(Site.HANIME, tasks, pages, selected,
                    write = { _, _ -> error("Unexpected write") }, browse = {}, create = {}, close = {})
            }
        }
        ui.onNodeWithText(playlist.name).assertExists()
        ui.onNode(isToggleable()).assertDoesNotExist()
        ui.onNodeWithText(label(R.string.account_new)).assertIsNotEnabled()
        ui.onNodeWithText(label(R.string.account_done)).assertIsEnabled()
        ui.runOnIdle { selected = setOf(playlist.id) }
        ui.onNode(isToggleable()).assertIsEnabled().assertIsOn()
    }

    @Test fun followCannotDismissUntilWriteCompletes() = pendingFollow(fail = false)
    @Test fun followCanDismissAfterFailure() = pendingFollow(fail = true)

    private fun pendingFollow(fail: Boolean) {
        val target = FollowTarget("model", "1", "One", "/models/one/")
        val gate = CompletableDeferred<Unit>()
        var open by mutableStateOf(true)
        var writes = 0
        ui.setContent {
            if (open) MaterialTheme {
                FollowPicker(listOf(target), load = { emptyList() }, write = { item, enable ->
                    check(item == target && enable)
                    writes++
                    gate.await()
                    if (fail) rejected()
                }, close = { open = false })
            }
        }
        val done = ui.onNodeWithText(label(R.string.account_done))
        ui.onNodeWithText(label(R.string.account_follow)).performClick()
        done.assertIsNotEnabled().performTouchInput { click() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.runOnIdle { check(open && writes == 1); gate.complete(Unit) }
        ui.onNodeWithText(label(if (fail) R.string.account_failure else R.string.account_unfollow)).assertExists()
        done.assertIsEnabled().performClick()
        ui.runOnIdle { check(!open && writes == 1) }
    }
}
