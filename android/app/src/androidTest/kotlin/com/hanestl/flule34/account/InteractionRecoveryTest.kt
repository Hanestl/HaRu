package com.hanestl.flule34.account

import com.hanestl.flule34.pressDialogWindowBack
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
    private val prefName = "offline-actions-${java.util.UUID.randomUUID()}"
    private val preferences = instrumentation.targetContext.getSharedPreferences(prefName, 0)
    @org.junit.After fun cleanup() { instrumentation.targetContext.deleteSharedPreferences(prefName) }

    @Test fun playFromInCardMenuDispatchesOnlyToTheLocalQueue() {
        val selected = Video(Site.HANIME, "queue-entry", "Sample", "")
        var open by mutableStateOf(true)
        var played: Video? = null
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(com.hanestl.flule34.LocalPlayFrom provides { item -> played = item }) {
                    if (open) VideoActions(selected, { error("Unexpected detail navigation") },
                        signedIn = false, loadDetail = { _, item -> Detail(item, emptyList()) },
                        fetch = { error("Unexpected website interaction") }) { open = false }
                }
            }
        }
        ui.onNodeWithText(label(R.string.local_queue_play_from)).assertIsDisplayed().performClick()
        ui.runOnIdle { check(!open && played == selected) }
    }

    @Test fun warmCacheKeepsTheEntireWebsiteGroupUntilRefreshFinishes() {
        preferences.edit().putString("account_R34_id", "offline").apply()
        val gate = CompletableDeferred<Unit>()
        val sample = Video(Site.R34, "warm", "Sample", "")
        ui.setContent {
            MaterialTheme {
                DetailInteractions(Detail(sample, emptyList()), {}, accountPrefs = preferences,
                    cached = { _, _ -> R34Buttons(Actions(favorite = true)) },
                    fetch = { gate.await(); Actions(favorite = false) }) { actions, _, _, _, _ -> actions() }
            }
        }
        ui.onNodeWithText(label(R.string.detail_action_favorited)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.account_lists)).assertIsEnabled()
        ui.onNodeWithTag("site-loading").assertDoesNotExist()
        ui.runOnIdle { gate.complete(Unit) }
        ui.onNodeWithText(label(R.string.account_favorites)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.account_lists)).assertIsEnabled()
    }

    @Test fun shelfFavoriteKeepsVisibleRetryUntilDetailActionsLoad() {
        preferences.edit().putString("account_R34_id", "test").apply()
        val video = Video(Site.R34, "42", "Offline", "")
        val cache = R34Favorites()
        cache.listed("test", cache.session("test"), listOf(video))
        var reads = 0
        ui.setContent {
            MaterialTheme {
                DetailInteractions(Detail(video, emptyList()), {}, accountPrefs = preferences,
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
        ui.waitUntil(5000) { ui.onAllNodes(hasText(label(R.string.account_retry))).fetchSemanticsNodes().isNotEmpty() }
        favorite.assertDoesNotExist()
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

    @Test fun siteReadDoesNotChangeLocalActionsOrTriggerAnyWrite() {
        val gate = CompletableDeferred<Unit>()
        val video = Video(Site.R34, "pending-${java.util.UUID.randomUUID()}", "Offline", "")
        preferences.edit().putString("account_R34_id", "offline").apply()
        var writes = 0
        ui.setContent {
            MaterialTheme {
                VideoActions(video, {}, loadDetail = { _, item -> Detail(item, emptyList()) },
                    accountPrefs = preferences, fetch = { gate.await(); Actions(favorite = true) },
                    favorite = { _, _ -> writes++ }) { error("Unexpected dismissal") }
            }
        }
        val local = ui.onNode(hasText(label(R.string.device_favorite)) and hasAnyAncestor(hasTestTag("menu-device")))
        val website = ui.onNodeWithText(label(R.string.card_unfavorite))
        local.assertIsDisplayed().assertIsEnabled()
        val before = local.getUnclippedBoundsInRoot()
        ui.onNodeWithTag("site-loading").assertExists()
        website.assertDoesNotExist()
        ui.runOnIdle { gate.complete(Unit) }
        local.assertIsDisplayed().assertIsEnabled()
        // The sheet may resize; the relative order and width of its local controls must not change.
        val after = local.getUnclippedBoundsInRoot()
        check(after.right - after.left == before.right - before.left)
        website.assertIsEnabled()
        ui.onNodeWithTag("site-loading").assertDoesNotExist()
        ui.runOnIdle { check(writes == 0) }
    }

    private fun cardMenu(pendingRead: Boolean = false, fail: Boolean = false) {
        val gate = CompletableDeferred<Unit>()
        var open by mutableStateOf(true)
        var writes = 0
        var saved = false
        val video = Video(Site.R34, "menu-${java.util.UUID.randomUUID()}", "Offline", "")
        ui.setContent {
            if (open) MaterialTheme {
                VideoActions(video, {}, loadDetail = { _, item -> Detail(item, emptyList()) }, signedIn = true,
                    accountPrefs = preferences,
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
            ui.onNodeWithTag("site-loading").assertExists()
        } else {
            val favorite = hasText(label(R.string.account_favorites)) and isEnabled() and hasAnyAncestor(hasTestTag("menu-site"))
            ui.waitUntil(5000) { ui.onAllNodes(favorite).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(favorite).performScrollTo().performClick()
            share.assertIsEnabled()
            ui.onNode(hasText(label(R.string.device_favorite)) and hasAnyAncestor(hasTestTag("menu-device"))).assertIsEnabled()
            share.pressDialogWindowBack()
            share.assertExists()
            ui.runOnIdle { check(open && writes == 1 && !saved); gate.complete(Unit) }
            if (fail) {
                ui.onNodeWithText(label(R.string.account_failure)).assertExists()
                share.assertIsEnabled()
            }
        }
        if (pendingRead || fail) share.pressDialogWindowBack()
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
        done.pressDialogWindowBack()
        ui.runOnIdle { check(open && writes == 1); gate.complete(Unit) }
        ui.onNodeWithText(label(if (fail) R.string.account_failure else R.string.account_unfollow)).assertExists()
        done.assertIsEnabled().performClick()
        ui.runOnIdle { check(!open && writes == 1) }
    }
}
