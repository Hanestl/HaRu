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
import com.hanestl.flule34.VideoArtists
import com.hanestl.flule34.feed.CardDownload
import com.hanestl.flule34.feed.VideoActions
import com.hanestl.flule34.network.DiscoveryItem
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

    @Test fun historyOpensTheOfficialPageOnlyWhenRequestedWithoutFetchingTheVideo() {
        var showing by mutableStateOf(true)
        var visits = 0
        ui.setContent {
            CompositionLocalProvider(LocalRuleHistoryPage provides { visits++ }) {
                if (showing) VideoActions(Video(Site.R34, "21", "Sample", ""), {}, signedIn = true,
                    accountPrefs = preferences, cached = { _, _ -> R34Buttons() },
                    loadDetail = { _, _ -> error("No watch request") }, fetch = { error("No interaction read") }) {
                    showing = false
                }
            }
        }
        ui.onNodeWithText(label(R.string.account_remove)).assertDoesNotExist()
        ui.runOnIdle { check(visits == 0) }
        ui.onNodeWithText(label(R.string.rule_manage_website_history)).performScrollTo().performClick()
        ui.runOnIdle { check(!showing && visits == 1) }
    }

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
                    fetch = { gate.await(); Actions(favorite = false) }) { actions, _, _ -> actions() }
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
                    }) { actions, _, _ -> Column { actions() } }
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
        ui.onNodeWithText(label(R.string.account_follow)).assertDoesNotExist()
        ui.runOnIdle { check(reads == 2) }
    }

    private fun selectFavorite() {
        ui.onNodeWithText(label(R.string.card_manage_favorite)).performScrollTo().performClick()
    }

    @Test fun openingAndClosingCardWithOnlyShelfMembershipDoesNotFetchAnything() {
        preferences.edit().putString("account_R34_id", "first").apply()
        val sample = Video(Site.R34, "partial", "Sample", "")
        var open by mutableStateOf(true)
        var reads = 0
        ui.setContent {
            if (open) MaterialTheme {
                VideoActions(sample, {}, accountPrefs = preferences,
                    cached = { _, _ -> R34Buttons(favorite = true) },
                    fetch = { reads++; Actions() }, loadDetail = { _, item -> reads++; Detail(item, emptyList()) }) {
                    open = false
                }
            }
        }
        ui.onNodeWithText(label(R.string.card_manage_favorite)).assertDoesNotExist()
        ui.onNodeWithText(label(R.string.account_lists)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.card_unfavorite)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.downloads_add)).assertIsEnabled().pressDialogWindowBack()
        ui.waitUntil(5000) { !open }
        ui.runOnIdle { check(reads == 0) }
    }

    @Test fun unknownFavoriteCanRetryButCannotWriteOrSurviveAnOwnerChange() {
        preferences.edit().putString("account_R34_id", "first").apply()
        val video = Video(Site.R34, "missing-control", "Offline", "")
        var reads = 0
        var writes = 0
        ui.setContent {
            MaterialTheme {
                VideoActions(video, {}, accountPrefs = preferences,
                    cached = { _, _ -> R34Buttons(Actions()) },
                    fetch = { Actions(hasFavoriteControl = ++reads == 2) },
                    favorite = { _, _ -> writes++ }) { error("Unexpected dismissal") }
            }
        }
        ui.onNodeWithText(label(R.string.card_manage_favorite)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.card_add_favorite)).assertDoesNotExist()
        ui.runOnIdle { check(reads == 0) }
        selectFavorite()
        ui.onNodeWithTag("card-confirm-action").assertDoesNotExist()
        ui.onNodeWithText(label(R.string.card_unknown_favorite)).assertExists()
        ui.onNodeWithText(label(R.string.account_retry)).performScrollTo().performClick()
        ui.onNodeWithTag("card-confirm-action").assertTextEquals(label(R.string.card_add_favorite))
        ui.runOnIdle { preferences.edit().putString("account_R34_id", "second").apply() }
        ui.onNodeWithTag("card-confirm-action").assertDoesNotExist()
        ui.onNodeWithText(label(R.string.card_manage_favorite)).assertIsEnabled()
        ui.runOnIdle { check(reads == 2 && writes == 0) }
    }

    @Test fun cachedFavoriteWritesOnceAndFailureRetryOnlyReads() {
        preferences.edit().putString("account_R34_id", "first").apply()
        val video = Video(Site.R34, "shelf", "Offline", "")
        var reads = 0
        val changes = mutableListOf<Boolean>()
        ui.setContent {
            MaterialTheme {
                VideoActions(video, {}, accountPrefs = preferences,
                    cached = { _, _ -> R34Buttons(favorite = true) },
                    fetch = { reads++; Actions(hasFavoriteControl = true) },
                    favorite = { _, enabled -> changes.add(enabled); rejected() }) { error("Unexpected dismissal") }
            }
        }
        ui.onNodeWithText(label(R.string.card_unfavorite)).performScrollTo().performClick()
        ui.runOnIdle { check(reads == 0 && changes == listOf(false)) }
        ui.onNodeWithText(label(R.string.card_manage_favorite)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.account_refresh)).performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.card_add_favorite)).assertIsEnabled()
        ui.onNodeWithTag("card-confirm-action").assertDoesNotExist()
        ui.runOnIdle { check(reads == 1 && changes == listOf(false)) }
    }

    @Test fun hanimeLikeChecksOnlyOnceAndSharesTheResultWithWatchLater() {
        preferences.edit().putString("account_HANIME_id", "first").apply()
        val video = Video(Site.HANIME, "like", "Offline", "")
        var reads = 0
        ui.setContent {
            MaterialTheme {
                VideoActions(video, {}, accountPrefs = preferences,
                    cached = { _, _ -> R34Buttons() },
                    fetch = { reads++; Actions(liked = true, favorite = true) },
                    favorite = { _, _ -> error("Unexpected save") }) { error("Unexpected dismissal") }
            }
        }
        ui.onNodeWithText(label(R.string.card_manage_saved)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.card_manage_like)).performScrollTo().performClick()
        ui.onNodeWithTag("card-confirm-action").assertTextEquals(label(R.string.card_unlike))
        ui.onNodeWithText(label(R.string.feed_cancel)).performClick()
        ui.onNodeWithText(label(R.string.card_unsave)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.card_unlike)).assertIsEnabled()
        ui.runOnIdle { check(reads == 1) }
    }

    @Test fun warmCardResetsWebsiteActionsAndShelfRemovalOnAccountSwitch() {
        preferences.edit().putString("account_R34_id", "first").apply()
        val sample = Video(Site.R34, "cached", "Sample", "")
        var reads = 0
        ui.setContent {
            MaterialTheme {
                VideoActions(sample, {}, accountPrefs = preferences,
                    cached = { _, owner -> if (owner == "first") R34Buttons(Actions()) else R34Buttons() },
                    fetch = { reads++; Actions() }, loadDetail = { _, item -> reads++; Detail(item, emptyList()) },
                    removeFromLibrary = { error("Stale shelf removal") }, removeLabel = R.string.card_unfavorite,
                ) { error("Unexpected dismissal") }
            }
        }
        ui.onNodeWithText(label(R.string.account_lists)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.card_unfavorite)).assertIsEnabled()
        ui.runOnIdle { preferences.edit().putString("account_R34_id", "second").apply() }
        ui.onNodeWithText(label(R.string.account_lists)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.card_unfavorite)).assertDoesNotExist()
        ui.onNodeWithText(label(R.string.card_manage_favorite)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.downloads_add)).assertIsEnabled()
        ui.runOnIdle { check(reads == 0) }
    }

    @Test fun switchingOwnerDiscardsPendingWebsiteAndDownloadReads() {
        val sample = Video(Site.R34, "pending", "Sample", "")
        preferences.edit().putString("account_R34_id", "first").apply()
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        var cancelled = 0
        suspend fun awaitGate() {
            reads++
            try { gate.await() } finally { if (!gate.isCompleted) cancelled++ }
        }
        ui.setContent {
            MaterialTheme {
                VideoActions(sample, {}, accountPrefs = preferences, cached = { _, _ -> R34Buttons() },
                    fetch = { awaitGate(); Actions(favorite = true) },
                    loadDetail = { _, item -> awaitGate(); Detail(item, emptyList()) }) { error("Unexpected dismissal") }
            }
        }
        ui.runOnIdle { check(reads == 0) }
        selectFavorite()
        ui.onNodeWithText(label(R.string.downloads_add)).performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.card_preparing_download)).assertIsNotEnabled()
        ui.onNodeWithTag("site-loading").assertExists()
        ui.runOnIdle { check(reads == 2); preferences.edit().putString("account_R34_id", "second").apply() }
        ui.waitUntil(5000) { cancelled == 2 }
        ui.runOnIdle { gate.complete(Unit) }
        ui.onNodeWithText(label(R.string.card_manage_favorite)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.downloads_add)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.card_unfavorite)).assertDoesNotExist()
        ui.runOnIdle { check(reads == 2) }
    }

    @Test fun downloadClickHandsOffOnceWhenDetailArrives() {
        val sample = Video(Site.R34, "download", "Sample", "")
        val gate = CompletableDeferred<Unit>()
        var clicks = 0
        var reads = 0
        var revision by mutableIntStateOf(0)
        ui.setContent {
            MaterialTheme {
                CardDownload(sample, current = { true }, load = { _, item ->
                    reads++
                    gate.await()
                    Detail(item, emptyList())
                }) { detail, trigger ->
                    check(detail.video == sample && revision >= 0)
                    trigger { clicks++ }
                }
            }
        }
        val download = ui.onNodeWithText(label(R.string.downloads_add))
        download.performClick()
        ui.onNodeWithText(label(R.string.card_preparing_download)).assertIsNotEnabled()
        ui.runOnIdle { check(reads == 1 && clicks == 0); gate.complete(Unit) }
        ui.runOnIdle { check(clicks == 1); revision++ }
        ui.runOnIdle { check(clicks == 1 && reads == 1) }
        download.performClick()
        ui.runOnIdle { check(clicks == 2 && reads == 2) }
    }

    @Test fun failedDownloadRetriesOnlyTheDetailRequest() {
        var detailReads = 0
        var siteReads = 0
        preferences.edit().putString("account_HANIME_id", "offline").apply()
        ui.setContent {
            MaterialTheme {
                VideoActions(Video(Site.HANIME, "retry", "Offline", ""), {}, accountPrefs = preferences,
                    cached = { _, _ -> R34Buttons() }, fetch = { siteReads++; Actions() },
                    loadDetail = { _, _ -> detailReads++; error("Offline") }) { error("Unexpected dismissal") }
            }
        }
        ui.runOnIdle { check(detailReads == 0 && siteReads == 0) }
        ui.onNodeWithText(label(R.string.downloads_add)).performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.card_retry_download)).performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.card_retry_download)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.haru_share)).assertIsEnabled()
        ui.runOnIdle { check(detailReads == 2 && siteReads == 0) }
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
                    accountPrefs = preferences, cached = { _, _ -> R34Buttons() },
                    fetch = { gate.await(); Actions(favorite = true) },
                    favorite = { _, _ -> writes++ }) { error("Unexpected dismissal") }
            }
        }
        val local = ui.onNode(hasText(label(R.string.device_favorite)) and hasAnyAncestor(hasTestTag("menu-device")))
        val website = ui.onNodeWithText(label(R.string.card_unfavorite))
        local.assertIsDisplayed().assertIsEnabled()
        selectFavorite()
        val before = local.getUnclippedBoundsInRoot()
        ui.onNodeWithTag("site-loading").assertExists()
        ui.onNodeWithText(label(R.string.card_manage_favorite)).assertIsNotEnabled()
        website.assertDoesNotExist()
        ui.runOnIdle { gate.complete(Unit) }
        ui.onNodeWithTag("card-confirm-action").assertTextEquals(label(R.string.card_unfavorite))
        ui.onNodeWithText(label(R.string.feed_cancel)).performClick()
        local.performScrollTo().assertIsDisplayed().assertIsEnabled()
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
                    accountPrefs = preferences, cached = { _, _ -> R34Buttons() },
                    fetch = { if (pendingRead) gate.await(); Actions(hasFavoriteControl = true) },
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
        selectFavorite()
        if (pendingRead) {
            ui.onNodeWithTag("site-loading").assertExists()
        } else {
            ui.runOnIdle { check(writes == 0) }
            ui.onNodeWithTag("card-confirm-action").assertTextEquals(label(R.string.card_add_favorite)).performClick()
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

    private val first = FollowTarget("model", "1", "One", "/models/one/")
    private val second = FollowTarget("model", "2", "Two", "/models/two/")

    private fun showRuleArtists(
        targets: List<FollowTarget>, load: suspend (Int) -> List<CollectionItem>, onVideoRead: () -> Unit = {},
        write: suspend (FollowTarget, Boolean) -> Unit,
    ) {
        preferences.edit().putString("account_R34_id", "offline").apply()
        val detail = Detail(Video(Site.R34, "42", "Offline", ""), emptyList(),
            artists = targets.filter { it.type == "model" }.map { it.name },
            collections = targets.map { DiscoveryItem(it.id, it.name, it.path, it.type) })
        val state = Actions(targets = targets)
        ui.setContent {
            MaterialTheme {
                DetailInteractions(detail, {}, accountPrefs = preferences,
                    cached = { _, _ -> R34Buttons(state) }, fetch = { onVideoRead(); state },
                    loadFollowing = { load(it) }, changeFollow = { _, target, enable -> write(target, enable) },
                ) { actions, _, subscriptions ->
                    Column {
                        actions()
                        VideoArtists(detail, collectionSubscription = subscriptions.collection) { _, _ -> error("Unexpected search") }
                    }
                }
            }
        }
    }

    private fun unsubscribe(target: FollowTarget) =
        ui.onNodeWithContentDescription(label(R.string.account_unfollow) + "，" + target.name)

    @Test fun categoriesAndTagsDoNotTriggerSubscriptionLookup() {
        var reads = 0
        showRuleArtists(listOf(FollowTarget("category", "1", "Blue", "/categories/blue/"),
            FollowTarget("tag", "2", "Cloud", "/tags/cloud/")), load = { reads++; emptyList() }) { _, _ ->
            error("Unexpected write")
        }
        ui.onNodeWithText(label(R.string.account_lists)).assertIsEnabled()
        ui.runOnIdle { check(reads == 0) }
    }

    @Test fun detailArtistsDoNotOfferSubscribeForAnUnseenPage() {
        var retry = false
        var writes = 0
        showRuleArtists(listOf(first, second), load = { page ->
            if (retry && page > 1) emptyList() else listOf(CollectionItem(first.id, first.name, first.path))
        }) { target, enable -> check(target == second && enable); writes++ }
        val subscribe = ui.onNodeWithText(label(R.string.account_follow))
        subscribe.assertDoesNotExist()
        unsubscribe(first).assertIsDisplayed()
        unsubscribe(second).assertDoesNotExist()
        ui.runOnIdle { check(writes == 0); retry = true }
        ui.onNodeWithText(label(R.string.account_retry)).performClick()
        subscribe.assertIsEnabled().performClick()
        ui.runOnIdle { check(writes == 1) }
        unsubscribe(first).assertIsDisplayed()
        unsubscribe(second).assertIsDisplayed()
    }

    @Test fun detailArtistRetriesLookupBeforeOfferingUnfollow() {
        var retry = false
        var intended: Boolean? = null
        showRuleArtists(listOf(second), load = { page ->
            if (!retry) throw java.io.IOException("Offline")
            val row = if (page == 1) first else second
            listOf(CollectionItem(row.id, row.name, row.path))
        }) { item, enable -> check(item == second); intended = enable }
        ui.onNodeWithText(label(R.string.account_follow)).assertDoesNotExist()
        ui.runOnIdle { check(intended == null); retry = true }
        ui.onNodeWithText(label(R.string.account_retry)).performClick()
        unsubscribe(second).assertIsEnabled().performClick()
        val prompt = instrumentation.targetContext.getString(R.string.libscope_rule_unsubscribe_prompt, second.name)
        ui.onNodeWithText(prompt).assertIsDisplayed()
        ui.runOnIdle { check(intended == null) }
        ui.onNodeWithText(label(R.string.libscope_rule_confirm)).performClick()
        ui.runOnIdle { check(intended == false) }
    }

    @Test fun artistFollowBlocksDuplicateWritesUntilSuccess() = pendingFollow(fail = false)
    @Test fun failedArtistFollowKeepsTheOriginalAction() = pendingFollow(fail = true)

    private fun pendingFollow(fail: Boolean) {
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        var reads = 0
        showRuleArtists(listOf(first), load = { emptyList() }, onVideoRead = { reads++ }) { item, enable ->
            check(item == first && enable)
            writes++
            gate.await()
            if (fail) rejected()
        }
        val subscribe = ui.onNodeWithText(label(R.string.account_follow))
        val before = ui.runOnIdle { reads }
        subscribe.assertIsEnabled().performClick()
        subscribe.assertIsNotEnabled().performTouchInput { click() }
        ui.runOnIdle { check(writes == 1); gate.complete(Unit) }
        if (fail) {
            ui.onNodeWithText(label(R.string.account_failure)).assertExists()
            subscribe.assertIsEnabled()
            unsubscribe(first).assertDoesNotExist()
        } else {
            unsubscribe(first).assertIsEnabled()
            subscribe.assertDoesNotExist()
        }
        ui.runOnIdle { check(writes == 1 && reads == before) }
    }
}
