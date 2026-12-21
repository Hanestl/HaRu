package com.hanestl.flule34

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.hanestl.flule34.translate.LocalSuggestions
import com.hanestl.flule34.translate.TagSuggestion
import com.hanestl.flule34.translate.TitleSuggestion
import com.hanestl.flule34.translate.Options
import com.hanestl.flule34.translate.Provider
import com.hanestl.flule34.translate.ProviderCards
import com.hanestl.flule34.translate.TranslationPreferences
import com.hanestl.flule34.translate.Translations
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import coil3.network.httpHeaders
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.activity.ComponentActivity
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import android.view.WindowManager
import android.provider.Settings
import com.hanestl.flule34.downloads.DownloadPermissionDialog
import com.hanestl.flule34.downloads.PermissionRequest
import com.hanestl.flule34.downloads.PermissionStep
import com.hanestl.flule34.downloads.rememberPermissionGate
import com.hanestl.flule34.downloads.permissionSettings
import com.hanestl.flule34.feed.FeedState
import com.hanestl.flule34.feed.FeedTile
import com.hanestl.flule34.feed.VideoActions
import com.hanestl.flule34.feed.PreviewDialog
import com.hanestl.flule34.feed.HomeRanges
import com.hanestl.flule34.feed.rememberFeedBack
import com.hanestl.flule34.feed.Filters
import com.hanestl.flule34.feed.Listing
import com.hanestl.flule34.feed.loadFeedPage
import com.hanestl.flule34.feed.SearchSites
import com.hanestl.flule34.feed.Timeline
import com.hanestl.flule34.feed.VideoTimeline
import com.hanestl.flule34.network.VerificationRequired
import org.junit.Before
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.player.silentWav
import com.hanestl.flule34.account.AccountShelf
import com.hanestl.flule34.account.CollectionItem
import com.hanestl.flule34.account.Page
import com.hanestl.flule34.account.Shelf
import com.hanestl.flule34.account.ShelfContents
import com.hanestl.flule34.account.ShelfVideoGrid
import com.hanestl.flule34.account.accountApi
import com.hanestl.flule34.account.SubscriptionGrid
import com.hanestl.flule34.account.SubscriptionBrowser
import com.hanestl.flule34.account.SubscriptionActivityCache
import com.hanestl.flule34.account.SubscriptionStamp
import com.hanestl.flule34.account.rememberShelfPages
import com.hanestl.flule34.account.rememberTasks
import com.hanestl.flule34.account.Status
import com.hanestl.flule34.account.DurationBounds
import com.hanestl.flule34.account.DurationDialog
import androidx.compose.runtime.mutableIntStateOf
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain

@RunWith(AndroidJUnit4::class)
class NativeUiTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
    private val ui = createAndroidComposeRule<ComponentActivity>()

    // Keep sample titles offline until the last composition has been disposed.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        private lateinit var original: Options

        override fun before() {
            // Before API 28 a non-touch window can refocus its first focusable child
            // on clearFocus(). A semantics click alone does not enter touch mode.
            if (android.os.Build.VERSION.SDK_INT < 28) {
                InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
            }
            val options = Translations.get(app).options
            original = options.value
            options.value = original.copy(automatic = emptySet())
        }

        override fun after() {
            Translations.get(app).options.value = original
        }
    }).around(ui)

    @Before fun keepTestActivityVisible() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.prepareLegacyFocusRoot()
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    @Test fun systemBarIconsFollowInAppThemeAndRestoreWindowOnDisposal() {
        val dark = androidx.compose.runtime.mutableStateOf<Boolean?>(false)
        fun appearance() = ui.runOnIdle {
            val window = ui.activity.window
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            Triple(controller.isAppearanceLightStatusBars, controller.isAppearanceLightNavigationBars,
                if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced else false)
        }
        val original = appearance()
        ui.setContent {
            dark.value?.let { HaruSystemBars(it) }
            Text("Offline")
        }
        for (night in listOf(false, true, false)) {
            ui.runOnIdle { dark.value = night }
            val (status, navigation, contrast) = appearance()
            check(status == !night)
            if (android.os.Build.VERSION.SDK_INT >= 26) check(navigation == !night)
            check(!contrast)
        }
        ui.runOnIdle { dark.value = null }
        check(appearance() == original)
    }

    private fun checkIsolatedPackage() = requireOfflineDebugApp(app)

    private fun awaitNode(matcher: SemanticsMatcher) {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    }

    private fun SemanticsNodeInteraction.hostView() =
        (fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view

    private fun pressDialogBack(target: SemanticsMatcher) {
        ui.onNode(target).pressDialogWindowBack()
    }

    private fun pressPopupBack() {
        val popup = ui.onNode(isPopup()).assertIsDisplayed().hostView().rootView
        ui.runOnIdle {
            check(popup !== ui.activity.window.decorView)
            val key = android.view.KeyEvent.KEYCODE_BACK
            popup.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, key))
            popup.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, key))
        }
    }

    private fun captureRoot(): android.graphics.Bitmap {
        val root = ui.onRoot().assertIsDisplayed()
        if (android.os.Build.VERSION.SDK_INT >= 26) return root.captureToImage().asAndroidBitmap()
        // PixelCopy.request(Window, ...) is API 26+. Drawing the Compose host keeps
        // bitmap coordinates aligned with boundsInRoot and excludes other windows.
        val view = root.hostView()
        return ui.runOnIdle {
            android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                .also { view.draw(android.graphics.Canvas(it)) }
        }
    }

    @androidx.compose.runtime.Composable
    private fun OfflineReviewTheme(
        dark: Boolean = false, content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        val colors = haruFixedColorScheme(dark)
        MaterialTheme(colorScheme = colors) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = colors.background,
                contentColor = colors.onBackground, content = content)
        }
    }

    private fun captureOfflineReview(name: String) {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("haruCaptureOffline") != "true") return
        checkIsolatedPackage()
        saveOfflineImage(name, captureRoot())
    }

    private fun capturePlaylistOverlay(name: String, window: SemanticsMatcher) {
        if (InstrumentationRegistry.getArguments().getString("haruCaptureOffline") != "true") return
        checkIsolatedPackage()
        if (android.os.Build.VERSION.SDK_INT < 29) return
        ui.onNode(window).assertIsDisplayed()
        val image = ui.runOnIdle {
            val activity = ui.activity.window.decorView.rootView
            val overlay = android.view.inspector.WindowInspector.getGlobalWindowViews().single {
                it !== activity && it.isShown && it.hasWindowFocus() && it.context.packageName == app.packageName
            }
            // A popup has its own origin; draw only the two test windows, never the device screen.
            val base = IntArray(2).also { activity.getLocationOnScreen(it) }
            val origin = IntArray(2).also { overlay.getLocationOnScreen(it) }
            val x = origin[0] - base[0]
            val y = origin[1] - base[1]
            check(overlay.width > 0 && overlay.height > 0)
            check(x < activity.width && y < activity.height && x + overlay.width > 0 && y + overlay.height > 0)
            val bitmap = android.graphics.Bitmap.createBitmap(activity.width, activity.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            activity.draw(canvas)
            val params = overlay.layoutParams as? WindowManager.LayoutParams
            if (params != null && params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
                canvas.drawARGB((params.dimAmount * 255).toInt().coerceIn(0, 255), 0, 0, 0)
            }
            canvas.translate(x.toFloat(), y.toFloat())
            overlay.draw(canvas)
            bitmap
        }
        saveOfflineImage(name, image)
    }

    // Keep the real dialog, header and back handling, but never load a live login page.
    private fun setLoginContent(content: @androidx.compose.runtime.Composable () -> Unit) {
        val page: @androidx.compose.runtime.Composable (String) -> Unit = { url ->
            Text(url, Modifier.testTag("offline-login-page"))
        }
        ui.setContent {
            CompositionLocalProvider(com.hanestl.flule34.account.LocalLoginWebContent provides page, content = content)
        }
    }

    private fun assertLoginClosed() {
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        for (site in Site.entries) ui.onNodeWithTag("signin-${site.name}").assertDoesNotExist()
        ui.onNodeWithTag("offline-login-page").assertDoesNotExist()
    }

    private fun assertLoginSurface(site: Site) {
        val sheet = hasTestTag("signin-${site.name}")
        awaitNode(sheet)
        ui.onNode(sheet).assertIsDisplayed()
        val other = Site.entries.single { it != site }
        ui.onNodeWithTag("signin-${other.name}").assertDoesNotExist()
        val fields = if (site == Site.R34) 2 else 0
        ui.onAllNodes(hasSetTextAction() and hasAnyAncestor(sheet)).assertCountEquals(fields)
        val title = if (site == Site.R34) R.string.signin_form_r34_title else R.string.signin_web_title
        ui.onNode(hasText(app.getString(title)) and hasAnyAncestor(sheet)).assertIsDisplayed()
        if (site == Site.HANIME) {
            ui.onNodeWithTag("offline-login-page").assertIsDisplayed().assertTextEquals(site.base + "/login")
            ui.onNodeWithText(app.getString(R.string.websignin_hint)).assertIsDisplayed()
            ui.onNodeWithTag("signin-email").assertDoesNotExist()
            ui.onNodeWithTag("signin-password").assertDoesNotExist()
            ui.onNodeWithTag("signin-submit").assertDoesNotExist()
        } else {
            ui.onNodeWithTag("offline-login-page").assertDoesNotExist()
            ui.onNodeWithTag("signin-email").assertExists()
            ui.onNodeWithTag("signin-password").assertExists()
            ui.onNodeWithTag("signin-submit").assertExists()
        }
    }

    private fun captureEmptyLoginSheet(name: String) {
        if (InstrumentationRegistry.getArguments().getString("haruCaptureOffline") != "true") return
        checkIsolatedPackage()
        if (android.os.Build.VERSION.SDK_INT < 29) return
        val fields = ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
        check(fields.size == 2 && fields.all { it.config[SemanticsProperties.EditableText].isEmpty() })
        val image = ui.runOnIdle {
            val activity = ui.activity.window.decorView.rootView
            val sheet = android.view.inspector.WindowInspector.getGlobalWindowViews().single {
                it !== activity && it.isShown && it.hasWindowFocus() && it.context.packageName == app.packageName
            }
            android.graphics.Bitmap.createBitmap(sheet.width, sheet.height, android.graphics.Bitmap.Config.ARGB_8888)
                .also { bitmap ->
                    val canvas = android.graphics.Canvas(bitmap)
                    activity.draw(canvas)
                    sheet.draw(canvas)
                }
        }
        saveOfflineImage(name, image)
    }

    private fun saveOfflineImage(name: String, image: android.graphics.Bitmap) {
        try {
            check(name.matches(Regex("[a-z0-9-]+")))
            check(image.width > 0 && image.height > 0)
            File(requireNotNull(app.getExternalFilesDir(null)), "offline-$name.png").outputStream().use { out ->
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            image.recycle()
        }
    }

    @Test fun updatePromptStartsUpdateInPlaceAndGuardsAgainstRepeatTaps() {
        val item = Release("9.0.0", "$releaseRepository/tag/v9.0.0",
            "$releaseRepository/download/v9.0.0/HaRu-9.0.0.apk", "a".repeat(64), 1200L, "Offline test notes")
        val busy = androidx.compose.runtime.mutableStateOf(false)
        val failed = androidx.compose.runtime.mutableStateOf(false)
        val available = androidx.compose.runtime.mutableStateOf(true)
        var dismissed = 0
        var installs = 0
        ui.setContent {
            MaterialTheme {
                UpdatePrompt(if (available.value) item else item.copy(hash = ""), { dismissed++ },
                    { installs++; busy.value = true }, installing = busy.value, failed = failed.value)
            }
        }
        awaitNode(hasText(item.notes))
        val later = ui.onNodeWithText(app.getString(R.string.haru_later))
        val update = ui.onNodeWithText(app.getString(R.string.haru_update_now))
        later.performClick()
        ui.runOnIdle { check(dismissed == 1 && installs == 0) }
        update.assertIsEnabled().performClick()
        later.assertIsNotEnabled()
        update.assertIsNotEnabled()
        ui.onNodeWithText(app.getString(R.string.haru_hide_update)).assertIsEnabled().performClick()
        ui.runOnIdle { check(dismissed == 2 && busy.value) }
        ui.runOnIdle { check(installs == 1); busy.value = false; failed.value = true }
        ui.onNodeWithText(app.getString(R.string.haru_failed)).assertExists()
        update.assertIsEnabled()
        ui.runOnIdle { failed.value = false; available.value = false }
        update.assertIsNotEnabled()
        later.assertIsEnabled()
    }

    @Test fun queueStatsKeepViewsAndDateWithoutDuplicatingHanimeCaption() {
        val sample = Video(Site.HANIME, "42", "Offline", "", views = "1200", publishedLabel = "2026-08-18",
            duration = "2:10", rating = 92, ratingVotes = 30)
        val video = androidx.compose.runtime.mutableStateOf(sample)
        val queue = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    VideoStats(video.value, inQueue = queue.value)
                    if (!queue.value) VideoDescription(Detail(video.value, emptyList()))
                    Text("After stats")
                }
            }
        }
        val views = app.getString(R.string.vdetail_views, sample.views)
        val caption = app.getString(R.string.vdetail_views, "1,200") + " · " + sample.publishedLabel
        val rating = "92% · " + app.resources.getQuantityString(R.plurals.vdetail_votes, 30, 30)
        ui.onNodeWithText(caption).assertIsDisplayed()
        ui.onNodeWithText(views).assertDoesNotExist()
        ui.onNodeWithText(sample.publishedLabel).assertDoesNotExist()
        ui.runOnIdle { queue.value = true }
        for (site in Site.entries) {
            ui.runOnIdle { video.value = sample.copy(site = site) }
            ui.onNodeWithText(caption).assertDoesNotExist()
            for (label in listOf(sample.duration, views, rating, sample.publishedLabel)) {
                ui.onNodeWithText(label).assertIsDisplayed()
            }
        }
        ui.runOnIdle { video.value = Video(Site.R34, "43", "Empty", "") }
        check(ui.onNodeWithText("After stats").getUnclippedBoundsInRoot().top == 0.dp)
        ui.runOnIdle { queue.value = false; video.value = sample.copy(site = Site.R34) }
        ui.onNodeWithText(views).assertIsDisplayed()
        ui.onNodeWithText(sample.publishedLabel).assertIsDisplayed()
    }

    @Test fun compactDetailMembershipPreservesProgressAndFullLabelsInFourLanguages() {
        val resources = reviewLocales()
        val current = androidx.compose.runtime.mutableStateOf(resources.first().second)
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        ui.setContent {
            OfflineReviewTheme {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalResources provides current.value) {
                    Column(Modifier.wrapContentWidth().width(224.dp).testTag("membership-viewport")) {
                        DetailActionRow {
                            com.hanestl.flule34.account.DetailMembershipButtons(site.value,
                                com.hanestl.flule34.account.Actions(favorite = true),
                                pending = com.hanestl.flule34.account.DetailMutation.Membership,
                                toggle = { error("Unexpected save") }, playlist = { error("Unexpected playlist") })
                        }
                    }
                }
            }
        }
        ui.onNodeWithTag("membership-viewport").assertWidthIsEqualTo(224.dp)
        val progress = ui.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate),
            useUnmergedTree = true)
        for ((tag, localized) in resources) {
            for (target in Site.entries) {
                ui.runOnIdle { current.value = localized; site.value = target }
                val label = localized.getString(if (target == Site.HANIME) R.string.detail_action_saved
                    else R.string.detail_action_favorited)
                assertFullLabel(label, tag)
                val button = ui.onNodeWithText(label).assertIsNotEnabled().getUnclippedBoundsInRoot()
                val text = ui.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
                val circle = progress.assertIsDisplayed().assertWidthIsEqualTo(14.dp).assertHeightIsEqualTo(14.dp)
                    .getUnclippedBoundsInRoot()
                check(text.right <= circle.left && circle.right <= button.right) { "$tag: $target" }
            }
        }
    }

    @Test fun detailBusyIndicatorFollowsOnlyThePendingAction() {
        val pending = androidx.compose.runtime.mutableStateOf<com.hanestl.flule34.account.DetailMutation?>(null)
        ui.setContent {
            OfflineReviewTheme {
                val state = com.hanestl.flule34.account.Actions()
                DetailActionRow {
                    com.hanestl.flule34.account.HanimeRatingButtons(state, pending.value) { _, _ -> error("Unexpected rating") }
                    androidx.compose.material3.OutlinedButton({}) { Text("Offline local") }
                    com.hanestl.flule34.account.DetailMembershipButtons(Site.HANIME, state,
                        pending = pending.value, toggle = { error("Unexpected save") }, playlist = { error("Unexpected list") })
                }
            }
        }
        val like = hasText(app.getString(R.string.detail_action_like) + " · 0")
        val dislike = hasContentDescription(app.getString(R.string.account_dislike))
        val save = hasText(app.getString(R.string.account_saved))
        val indicator = hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)
        val actions = listOf(like, dislike, save)
        for ((index, action) in com.hanestl.flule34.account.DetailMutation.entries.withIndex()) {
            ui.runOnIdle { pending.value = action }
            actions.forEach { ui.onNode(it).assertIsNotEnabled() }
            ui.onNodeWithText("Offline local").assertIsEnabled()
            ui.onAllNodes(indicator, useUnmergedTree = true).assertCountEquals(1)
            val button = ui.onNode(actions[index]).getUnclippedBoundsInRoot()
            val progress = ui.onNode(indicator, useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
            check(progress.left >= button.left && progress.right <= button.right)
            check(progress.top >= button.top && progress.bottom <= button.bottom)
        }
        ui.runOnIdle { pending.value = null }
        ui.onAllNodes(indicator, useUnmergedTree = true).assertCountEquals(0)
        actions.forEach { ui.onNode(it).assertIsEnabled() }
    }

    @Test fun hanimeRatingsKeepZeroCountsAndAccessibleDislikeLabel() {
        val state = androidx.compose.runtime.mutableStateOf(com.hanestl.flule34.account.Actions())
        val events = mutableListOf<Pair<Boolean, Boolean>>()
        ui.setContent {
            OfflineReviewTheme {
                DetailActionRow {
                    com.hanestl.flule34.account.HanimeRatingButtons(state.value) { positive, enable ->
                        events.add(positive to enable)
                        state.value = state.value.copy(
                            liked = positive && enable, disliked = !positive && enable,
                            likes = if (positive && enable) 1 else 0, dislikes = if (!positive && enable) 1 else 0,
                        )
                    }
                }
            }
        }
        val like = ui.onNodeWithText(app.getString(R.string.detail_action_like) + " · 0")
        val dislike = ui.onNodeWithContentDescription(app.getString(R.string.account_dislike))
        dislike.assertTextEquals("0").assertIsNotSelected()
        like.assertIsNotSelected().performClick()
        ui.onNodeWithText(app.getString(R.string.detail_action_liked) + " · 1").assertIsSelected()
        dislike.performClick()
        like.assertIsNotSelected()
        dislike.assertTextEquals("1").assertIsSelected()
        captureOfflineReview("detail-hanime-rating-selected")
        dislike.performClick()
        dislike.assertTextEquals("0").assertIsNotSelected()
        ui.runOnIdle { check(events == listOf(true to true, false to true, false to false)) }
    }

    @Test fun detailMembershipButtonsFollowSiteOrderAndKeepLocalActionsWhileLoading() {
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        val ready = androidx.compose.runtime.mutableStateOf(false)
        val saved = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme {
                val video = Video(site.value, "offline", "Offline", "")
                Column {
                    DetailLocalActions(Detail(video, emptyList()), share = {}) { error("Unexpected library") }
                    if (ready.value) DetailActionRow {
                        com.hanestl.flule34.account.DetailMembershipButtons(site.value,
                            com.hanestl.flule34.account.Actions(favorite = saved.value),
                            toggle = { current -> check(current == saved.value); saved.value = !current },
                            playlist = { error("Unexpected playlist action") })
                    }
                }
            }
        }
        fun button(id: Int) = ui.onNode(hasText(app.getString(id)) and !hasAnyAncestor(hasTestTag("detail-device")))
        fun tiles() = listOf("favorite", "later", "download", "share").map {
            ui.onNodeWithTag("device-$it").assertIsDisplayed().getUnclippedBoundsInRoot()
        }
        val playlist = R.string.account_lists
        for (target in Site.entries) {
            ui.runOnIdle { site.value = target; ready.value = false }
            ui.onNodeWithTag("device-download").assertIsNotEnabled()
            val before = tiles()
            before.zipWithNext().forEach { (a, b) -> check(a.top == b.top && a.right <= b.left) }
            button(playlist).assertDoesNotExist()
            ui.runOnIdle { ready.value = true }
            check(tiles() == before)
            val order = if (target == Site.HANIME) listOf(playlist, R.string.account_saved)
                else listOf(R.string.account_favorites, playlist)
            val bounds = order.map { button(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
            bounds.zipWithNext().forEach { (a, b) -> check(a.bottom <= b.top || (a.top == b.top && a.right <= b.left)) }
            val idle = if (target == Site.HANIME) R.string.account_saved else R.string.account_favorites
            val active = if (target == Site.HANIME) R.string.detail_action_saved else R.string.detail_action_favorited
            button(idle).assertIsNotSelected().performClick()
            button(active).assertIsDisplayed().assertIsSelected()
            button(idle).assertDoesNotExist()
            captureOfflineReview("detail-${target.name.lowercase()}-membership-selected")
            button(active).performClick()
            button(idle).assertIsDisplayed().assertIsNotSelected()
            button(active).assertDoesNotExist()
        }
    }

    @Test fun detailDownloadStaysInPlaceAndFollowsDownloadableSources() {
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        val sources = androidx.compose.runtime.mutableStateOf(emptyList<Stream>())
        ui.setContent {
            OfflineReviewTheme {
                val video = Video(site.value, "offline", "Offline", "")
                DetailActionRow {
                    com.hanestl.flule34.downloads.DownloadButton(Detail(video, sources.value))
                }
            }
        }
        val button = ui.onNodeWithText(app.getString(R.string.downloads_add))
        val hls = Stream("https://example.invalid/fixture.m3u8?offline=1", "HLS")
        val mp4 = Stream("https://example.invalid/fixture.mp4", "720p")
        for (target in Site.entries) {
            ui.runOnIdle { site.value = target }
            val original = button.assertIsDisplayed().assertIsNotEnabled().getUnclippedBoundsInRoot()
            ui.runOnIdle { sources.value = listOf(hls) }
            button.assertIsNotEnabled()
            ui.runOnIdle { sources.value = listOf(hls, mp4) }
            check(button.assertIsEnabled().getUnclippedBoundsInRoot() == original)
            ui.runOnIdle { sources.value = emptyList() }
            check(button.assertIsNotEnabled().getUnclippedBoundsInRoot() == original)
        }
    }

    @Test fun compactDetailActionsWrapWithEightDpGaps() {
        ui.setContent {
            OfflineReviewTheme {
                androidx.compose.foundation.layout.Box(Modifier.wrapContentWidth().width(272.dp).testTag("action-viewport")) {
                    DetailActionRow {
                        listOf("Offline A", "Offline B", "Offline C").forEach { label ->
                            androidx.compose.foundation.layout.Box(Modifier.width(108.dp).testTag(label)) {
                                androidx.compose.material3.OutlinedButton({}, Modifier.fillMaxWidth()) {
                                    Text(label)
                                }
                            }
                        }
                    }
                }
            }
        }
        ui.onNodeWithTag("action-viewport").assertWidthIsEqualTo(272.dp)
        fun action(label: String) = ui.onNodeWithTag(label).assertIsDisplayed().getUnclippedBoundsInRoot()
        val first = action("Offline A")
        val second = action("Offline B")
        val third = action("Offline C")
        check(first.top == second.top && third.left == first.left)
        check(kotlin.math.abs((second.left - first.right).value - 8f) < 1f)
        check(kotlin.math.abs((third.top - first.bottom).value - 8f) < 1f)
    }

    @Test fun offlineDetailKeepsPlayerAndTabsAcrossBothSiteOverviews() {
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        ui.setContent {
            OfflineReviewTheme {
                androidx.compose.runtime.key(site.value) {
                    val video = Video(site.value, "offline", "Offline sample", "", duration = "2:10")
                    val data = Detail(video, emptyList(), description = "First\nSecond\nThird\nFourth")
                    val grid = androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState()
                    DetailBody(data, grid, comments = { Text("Offline discussion") }) {
                        DetailOverview(grid, emptyList(), 1, false, false, {}, {}) {
                            item { DetailHeading(video) { Text(video.title) } }
                            item {
                                val state = com.hanestl.flule34.account.Actions(likes = 12, dislikes = 1)
                                Column {
                                    DetailLocalActions(data, share = { error("Unexpected share") }) { error("Unexpected library") }
                                    DetailActionRow {
                                        if (video.site == Site.HANIME) {
                                            com.hanestl.flule34.account.HanimeRatingButtons(state) { _, _ -> error("Unexpected rating") }
                                        }
                                        com.hanestl.flule34.account.DetailMembershipButtons(video.site, state,
                                            toggle = { error("Unexpected save") }, playlist = { error("Unexpected list") })
                                    }
                                }
                            }
                            item { VideoDescription(data) }
                        }
                    }
                }
            }
        }
        val intro = ui.onNodeWithText(app.getString(R.string.vdetail_intro))
        val comments = ui.onNodeWithText(app.getString(R.string.account_comments))
        val expand = hasText(app.getString(R.string.vdetail_expand))
        val collapse = ui.onNodeWithText(app.getString(R.string.vdetail_collapse))
        for (target in Site.entries) {
            ui.runOnIdle { site.value = target }
            awaitNode(expand)
            val tabs = intro.assertIsSelected().getUnclippedBoundsInRoot()
            val title = ui.onNodeWithText("Offline sample").assertIsDisplayed().getUnclippedBoundsInRoot()
            check(tabs.top > 0.dp && tabs.bottom <= title.top)
            ui.onNodeWithText(app.getString(R.string.downloads_add)).assertIsDisplayed().assertIsNotEnabled()
            ui.onNodeWithTag("device-favorite").assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.haru_share)).assertIsDisplayed()
            val rating = ui.onNodeWithContentDescription(app.getString(R.string.account_dislike))
            if (target == Site.HANIME) rating.assertIsDisplayed() else rating.assertDoesNotExist()
            val name = "detail-${target.name.lowercase()}-overview"
            captureOfflineReview(name)
            ui.onNode(expand).performScrollTo().performClick()
            collapse.performScrollTo().assertIsDisplayed()
            comments.performClick().assertIsSelected()
            ui.onNodeWithText("Offline discussion").assertIsDisplayed()
            check(comments.getUnclippedBoundsInRoot().top == tabs.top)
            intro.performClick().assertIsSelected()
            collapse.assertIsDisplayed()
            check(intro.getUnclippedBoundsInRoot() == tabs)
            captureOfflineReview("$name-restored")
        }
    }

    @Test fun detailFailureKeepsRetryAndBackReachableOnShortScreens() {
        val short = androidx.compose.runtime.mutableStateOf(false)
        var retries = 0
        var returns = 0
        ui.setContent {
            OfflineReviewTheme {
                androidx.compose.foundation.layout.Box(if (short.value) Modifier.height(224.dp) else Modifier.fillMaxSize()) {
                    DetailLoadError(if (short.value) R.string.feed_unreachable else R.string.feed_timeout,
                        back = { returns++ }, retry = { retries++; short.value = true })
                }
            }
        }
        val back = ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back))
        val original = back.assertIsDisplayed().getUnclippedBoundsInRoot()
        val message = ui.onNodeWithText(app.getString(R.string.feed_timeout)).assertIsDisplayed()
        val retry = ui.onNodeWithText(app.getString(R.string.haru_retry)).assertIsDisplayed()
        check(message.getUnclippedBoundsInRoot().bottom < retry.getUnclippedBoundsInRoot().top)
        captureOfflineReview("detail-timeout")
        retry.performClick()
        message.assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.feed_unreachable)).performScrollTo().assertIsDisplayed()
        retry.performScrollTo().assertIsDisplayed()
        check(back.getUnclippedBoundsInRoot() == original)
        back.performClick()
        ui.runOnIdle { check(retries == 1 && returns == 1) }
    }

    @Test fun detailLoadingKeepsKnownStatsAndAllowsBack() {
        val sample = androidx.compose.runtime.mutableStateOf(Video(Site.R34, "offline", "", ""))
        var returned = false
        ui.setContent { OfflineReviewTheme { DetailLoading(sample.value) { returned = true } } }
        ui.onNodeWithText(app.getString(R.string.vdetail_intro)).assertIsSelected().assertIsNotEnabled()
        ui.onNodeWithText(app.getString(R.string.account_comments)).assertIsNotEnabled()
        ui.onAllNodesWithTag("detail-loading-block").assertCountEquals(13)
        captureOfflineReview("detail-loading-empty")
        ui.runOnIdle {
            sample.value = sample.value.copy(title = "  Sample  ", duration = "2:10", rating = 92, ratingVotes = 30)
        }
        ui.onNodeWithText("Sample").assertIsDisplayed()
        ui.onNodeWithText("2:10").assertIsDisplayed()
        ui.onNodeWithText("92%").assertIsDisplayed()
        ui.onAllNodesWithTag("detail-loading-block").assertCountEquals(10)
        captureOfflineReview("detail-loading-known")
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
        ui.runOnIdle { check(returned) }
    }

    @Test fun relatedCardsSwitchColumnsKeepMetadataAndRespectHiddenPreviews() {
        val sample = Video(Site.R34, "1", "Offline one", "", duration = "2:10", views = "1200", rating = 92)
        val entries = listOf(sample, sample.copy(id = "2", title = "Offline two"), sample.copy(id = "3", title = "Offline three"))
        val count = mutableIntStateOf(1)
        val hidden = androidx.compose.runtime.mutableStateOf(false)
        val visible = androidx.compose.runtime.mutableStateOf(true)
        var opened: Video? = null
        var previewed: Video? = null
        ui.setContent {
            OfflineReviewTheme {
                DetailOverview(androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState(),
                    if (visible.value) entries else emptyList(), count.intValue, hidden.value, true,
                    { opened = it }, { previewed = it }) {}
            }
        }
        val title = app.getString(R.string.vdetail_related)
        ui.onNodeWithText(title).assertIsDisplayed()
        val covers = ui.onAllNodesWithTag("feed-cover")
        val singleWidth = covers[0].fetchSemanticsNode().boundsInRoot.width
        ui.onAllNodesWithText("92%")[0].assertIsDisplayed()
        ui.onAllNodesWithText("1.2K")[0].assertIsDisplayed()
        val heading = ui.onNodeWithText(title).fetchSemanticsNode().boundsInRoot
        check(heading.bottom <= covers[0].fetchSemanticsNode().boundsInRoot.top)
        captureOfflineReview("related-single")
        ui.runOnIdle { count.intValue = 2 }
        covers.assertCountEquals(3)
        val first = covers[0].fetchSemanticsNode().boundsInRoot
        val second = covers[1].fetchSemanticsNode().boundsInRoot
        check(first.width < singleWidth * .6f && second.left >= first.right && first.top == second.top)
        check(kotlin.math.abs(first.width - second.width) < 2f)
        captureOfflineReview("related-double")
        covers[1].performTouchInput { longClick(durationMillis = 1100) }
        ui.runOnIdle { check(previewed == entries[1] && opened == null); hidden.value = true }
        covers[1].assert(!SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick))
        covers[2].performClick()
        ui.runOnIdle { check(opened == entries.last()); visible.value = false }
        ui.onNodeWithText(title).assertDoesNotExist()
        covers.assertCountEquals(0)
    }

    @Test fun episodeSelectorMarksCurrentAndOpensOnlyOtherEpisodes() {
        val current = Video(Site.HANIME, "1", "Episode one", "")
        val next = current.copy(id = "2", title = "Episode two")
        val opened = mutableListOf<Video>()
        ui.setContent {
            MaterialTheme {
                EpisodeSelector(Detail(current, emptyList(), series = listOf(current, next), seriesTitle = "Offline series")) { opened.add(it) }
            }
        }
        ui.onNodeWithText("Offline series").assertIsDisplayed()
        ui.onNodeWithText(app.resources.getQuantityString(R.plurals.vdetail_count, 2, 2)).assertIsDisplayed()
        ui.onNodeWithText(current.title).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.vdetail_expand)).performClick()
        awaitNode(hasText(current.title))
        ui.onNodeWithTag("episode-1").assertIsSelected()
        ui.onNodeWithText(app.getString(R.string.haru_current_episode)).assertIsDisplayed()
        ui.onNodeWithText(current.title).performScrollTo().performClick()
        ui.runOnIdle { check(opened.isEmpty()) }
        ui.onNodeWithText(app.getString(R.string.vdetail_expand)).performClick()
        awaitNode(hasTestTag("episode-grid"))
        ui.onNodeWithTag("episode-grid").performScrollToIndex(2)
        ui.onNodeWithTag("episode-2").assertIsNotSelected()
        ui.onNodeWithText(next.title).performScrollTo().performClick()
        ui.runOnIdle { check(opened == listOf(next)) }
    }

    @Test fun successiveEpisodeSelectionsReturnInOrderWithoutDuplicatePages() {
        val episodes = List(3) { Video(Site.HANIME, "$it", "Offline / $it & 50%", "") }
        val origin = episodes.first().copy(site = Site.R34, title = "Other site")
        lateinit var nav: androidx.navigation.NavHostController
        ui.setContent {
            OfflineReviewTheme {
                nav = rememberNavController()
                NavHost(nav, "library", Modifier.fillMaxSize()) {
                    composable("library") { Text("Offline library") }
                    composable(videoDetailRoute) { page ->
                        val active = page.detailVideo()
                        Column {
                            Text(active.title, Modifier.testTag("episode-page"))
                            if (active.site == Site.HANIME) {
                                EpisodeSelector(Detail(active, emptyList(), series = episodes, seriesTitle = "Demo"), 2) {
                                    nav.openVideoDetail(it)
                                }
                            }
                        }
                    }
                }
            }
        }
        fun expect(video: Video) {
            ui.waitForIdle()
            ui.onNodeWithTag("episode-page").assertTextContains(video.title)
            ui.onNodeWithTag("episode-grid").assertDoesNotExist()
            ui.runOnIdle { check(nav.currentBackStackEntry?.detailVideo() == video) }
        }
        ui.runOnIdle { nav.openVideoDetail(origin) }
        expect(origin)
        ui.runOnIdle { nav.openVideoDetail(episodes.first()) }
        expect(episodes.first())
        for (index in 1..2) {
            ui.onNodeWithText(app.getString(R.string.vdetail_expand)).performClick()
            awaitNode(hasTestTag("episode-grid"))
            ui.onNodeWithTag("episode-grid").performScrollToIndex(index + 1)
            val card = hasAnyAncestor(hasTestTag("episode-$index"))
            ui.onNode(hasTestTag("feed-cover") and card).performClick()
            expect(episodes[index])
            ui.runOnIdle { nav.openVideoDetail(episodes[index].copy(title = "Duplicate")) }
            expect(episodes[index])
        }
        for (prior in listOf(episodes[1], episodes[0], origin)) {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            expect(prior)
        }
        ui.runOnIdle { check(nav.popBackStack()) }
        ui.onNodeWithText("Offline library").assertIsDisplayed()
    }

    @Test fun seriesSheetCentersCurrentCardAndRespectsColumnCount() {
        val entries = List(31) { Video(Site.HANIME, it.toString(), "Episode $it", "", duration = "12:34") }
        val sample = Detail(entries[14], emptyList(), series = entries, seriesTitle = "Offline series")
        val columns = mutableIntStateOf(1)
        ui.setContent {
            OfflineReviewTheme { EpisodeSelector(sample, columns.intValue) { error("Current episode reopened") } }
        }
        for (count in 1..2) {
            ui.runOnIdle { columns.intValue = count }
            ui.onNodeWithText(app.getString(R.string.vdetail_expand)).performClick()
            awaitNode(hasTestTag("episode-14"))
            ui.waitForIdle()
            val viewport = ui.onNodeWithTag("episode-grid").getUnclippedBoundsInRoot()
            val current = ui.onNodeWithTag("episode-14").assertIsSelected().assertIsDisplayed()
            val bounds = current.getUnclippedBoundsInRoot()
            val fraction = (bounds.right - bounds.left) / (viewport.right - viewport.left)
            check(if (count == 1) fraction > .8f else fraction in .35f.. .51f)
            check(kotlin.math.abs((bounds.top + bounds.bottom - viewport.top - viewport.bottom).value) < 12f)
            capturePlaylistOverlay("series-$count-column", isDialog())
            ui.onNode(hasTestTag("feed-cover") and hasAnyAncestor(hasTestTag("episode-14"))).performClick()
            ui.waitForIdle()
            ui.onNodeWithTag("episode-grid").assertDoesNotExist()
        }
    }

    @Test fun onlyMemberCardsWithPublicProfilesNavigate() {
        val video = Video(Site.R34, "1", "Offline", "")
        val sample = Detail(video, emptyList(), uploader = "Sky / Sample", uploaderId = "765", uploaderVerified = true)
        val row = androidx.compose.runtime.mutableStateOf(sample)
        val opened = mutableListOf<Uploader>()
        ui.setContent { MaterialTheme { UploaderCard(row.value) { opened.add(it) } } }
        ui.onNodeWithTag("site-avatar-fallback", useUnmergedTree = true)
            .assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        ui.onNodeWithContentDescription(app.getString(R.string.uploader_verified)).assertIsDisplayed()
        ui.onNodeWithText(sample.uploader).performClick()
        ui.runOnIdle {
            val target = opened.single()
            check(target.id == "765" && target.verified && Uploader.decode(target.encode()) == target)
            row.value = sample.copy(video = video.copy(site = Site.HANIME))
        }
        ui.onNodeWithText(sample.uploader).assertHasNoClickAction()
        ui.runOnIdle { row.value = sample.copy(uploaderId = "") }
        ui.onNodeWithText(sample.uploader).assertHasNoClickAction()
    }

    @Test fun uploaderUnsubscribeIsIconOnlyAndCancellingKeepsTheSubscription() {
        val uploader = Uploader("765", "Sky", "", false)
        ui.setContent {
            MaterialTheme {
                UploaderScreen(uploader, {}, {}, loadProfile = { com.hanestl.flule34.account.Profile("765", "Sky") },
                    loadVideos = { emptyList() }, sessionActive = { true }, loadFollowing = {
                        listOf(com.hanestl.flule34.account.CollectionItem("765", "Sky", "/members/765/"))
                    })
            }
        }
        val label = app.getString(R.string.account_unfollow)
        val bell = hasContentDescription("$label，Sky")
        awaitNode(bell)
        ui.onNodeWithText(label).assertDoesNotExist()
        ui.onNode(bell).performClick()
        ui.onNodeWithText(label).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.feed_cancel)).performClick()
        ui.onNode(bell).assertIsDisplayed()
        ui.onNodeWithText(label).assertDoesNotExist()
    }

    @Test fun publicUploaderWorksWithoutLoginAndOffersNativeSignIn() {
        check(app.packageName.endsWith(".nativedebug"))
        val target = Uploader("765", "Sky", "", false)
        var returned = false
        ui.setContent {
            MaterialTheme {
                UploaderScreen(target, { error("Unexpected video") }, { returned = true },
                    loadProfile = { com.hanestl.flule34.account.Profile("765", "Sky profile", verified = true) },
                    loadVideos = { emptyList() }, sessionActive = { false })
            }
        }
        awaitNode(hasText(app.getString(R.string.uploader_empty)))
        ui.onNodeWithText("Sky profile").assertIsDisplayed()
        ui.onNodeWithTag("site-avatar-fallback", useUnmergedTree = true)
            .assertIsDisplayed().assertWidthIsEqualTo(64.dp).assertHeightIsEqualTo(64.dp)
        ui.onNodeWithText(app.getString(R.string.account_follow)).performClick()
        awaitNode(hasTestTag("signin-R34"))
        ui.onNodeWithTag("signin-HANIME").assertDoesNotExist()
        pressDialogBack(hasTestTag("signin-R34"))
        ui.waitUntil(5000) { ui.onAllNodes(hasTestTag("signin-R34")).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Sky profile").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.account_follow)).assertIsEnabled()
        ui.runOnIdle { check(!returned) }
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
        ui.runOnIdle { check(returned) }
    }

    @Test fun descriptionRechecksThreeLineLimitAfterResizingOnBothSites() {
        val width = androidx.compose.runtime.mutableStateOf(124.dp)
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        val line = "Sample description"
        val text = List(3) { line }.joinToString("\n")
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.wrapContentWidth().width(width.value)) {
                    VideoDescription(Detail(Video(site.value, "42", "Offline", ""), emptyList(), description = text))
                }
            }
        }
        val expand = hasText(app.getString(R.string.vdetail_expand))
        val collapse = hasText(app.getString(R.string.vdetail_collapse))
        for (target in listOf(Site.R34, Site.HANIME)) {
            ui.runOnIdle { site.value = target }
            awaitNode(expand)
            ui.onNode(expand).performClick()
            awaitNode(collapse)
            ui.runOnIdle { width.value = 320.dp }
            ui.onNodeWithText(text).assertIsDisplayed()
            ui.onNode(expand).assertDoesNotExist()
            ui.onNode(collapse).assertDoesNotExist()
            ui.runOnIdle { width.value = 124.dp }
            awaitNode(collapse)
            ui.onNode(collapse).performClick()
            awaitNode(expand)
        }
    }

    @Test fun hanimeCaptionSeparatesCreditsAndResetsExpansionForAnotherVideo() {
        val sample = Detail(Video(Site.HANIME, "1", "Sample", "", views = "1234567", publishedLabel = "2026-08-18"),
            emptyList(), description = "First\nSecond\nThird\nFourth", descriptionTitle = "Sample heading",
            uploader = "Sky", artists = listOf("Nova"))
        val current = androidx.compose.runtime.mutableStateOf(sample)
        ui.setContent { OfflineReviewTheme { Column { VideoDescription(current.value) } } }
        val credit = app.getString(R.string.vdetail_uploader_name, "Sky")
        val views = app.getString(R.string.vdetail_views, "1,234,567")
        val expand = hasText(app.getString(R.string.vdetail_expand))
        awaitNode(expand)
        ui.onNodeWithText(credit).assertIsDisplayed()
        ui.onNodeWithText("$views · 2026-08-18").assertIsDisplayed()
        ui.onNodeWithText("Sample heading").assertIsDisplayed()
        captureOfflineReview("hanime-description")
        ui.onNode(expand).performClick()
        ui.onNodeWithText(app.getString(R.string.vdetail_collapse)).assertIsDisplayed()
        captureOfflineReview("hanime-description-expanded")
        ui.runOnIdle { current.value = sample.copy(video = sample.video.copy(id = "2"), artists = listOf(" sKy ")) }
        awaitNode(expand)
        ui.onNodeWithText(credit).assertDoesNotExist()
        ui.runOnIdle { current.value = sample.copy(description = "Short") }
        ui.onNodeWithText("Short").assertIsDisplayed()
        ui.onNode(expand).assertDoesNotExist()
    }

    @Test fun signedOutArtistRequestsLoginWithoutUsingAnOldSubscription() {
        val data = Detail(Video(Site.HANIME, "42", "Sample", ""), emptyList(), artists = listOf("Nova", "Blue"))
        val stale = com.hanestl.flule34.account.ArtistSubscription(true, true) { error("Unexpected write") }
        var requests = 0
        val signedIn = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme {
                Column {
                    val action = com.hanestl.flule34.account.artistMenuAction(data, signedIn.value, stale) { requests++ }
                    VideoArtists(data, action) { _, _ -> error("Unexpected search") }
                }
            }
        }
        val follow = hasText(app.getString(R.string.account_follow)) and hasClickAction()
        ui.onNodeWithText("Blue").assertIsDisplayed()
        ui.onNode(unsubscribe("Blue")).assertDoesNotExist()
        ui.onNode(unsubscribe("Nova")).assertDoesNotExist()
        ui.onAllNodes(follow).assertCountEquals(2)[1].assertIsEnabled().performClick()
        ui.runOnIdle { check(requests == 1); signedIn.value = true }
        ui.onNode(follow).assertDoesNotExist()
        ui.onNode(unsubscribe("Nova")).assertDoesNotExist()
        ui.onNode(unsubscribe("Blue")).assertDoesNotExist()
        ui.runOnIdle { check(requests == 1) }
    }

    private fun detailUnsubscribeConfirmation(name: String): SemanticsNodeInteraction {
        val action = hasText(app.getString(R.string.libscope_rule_confirm)) and hasClickAction() and hasAnyAncestor(isDialog())
        awaitNode(action)
        val prompt = app.getString(R.string.libscope_rule_unsubscribe_prompt, name)
        ui.onNode(hasText(prompt) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        return ui.onNode(action).assertIsDisplayed()
    }

    @Test fun hanimeArtistRowSeparatesBrowsingFromSubscriptionAndRequiresConfirmation() {
        val data = Detail(Video(Site.HANIME, "42", "Sample", ""), emptyList(), artists = listOf("Nova"))
        val subscribed = androidx.compose.runtime.mutableStateOf(false)
        val available = androidx.compose.runtime.mutableStateOf(true)
        var changes = 0
        var opened = ""
        ui.setContent {
            OfflineReviewTheme {
                Column {
                    val action = if (!available.value) null else com.hanestl.flule34.account.ArtistSubscription(
                        subscribed.value, false,
                    ) { changes++; subscribed.value = !subscribed.value }
                    VideoArtists(data, action) { kind, name -> opened = "$kind:$name" }
                }
            }
        }
        val follow = hasText(app.getString(R.string.account_follow)) and hasClickAction()
        val bell = ui.onNode(unsubscribe("Nova"))
        ui.onNode(follow).assertIsDisplayed()
        ui.onNodeWithText("Nova").performClick()
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.runOnIdle { check(opened == "model:Nova" && changes == 0); opened = "" }
        ui.onNode(follow).performClick()
        ui.runOnIdle { check(opened.isEmpty() && changes == 1) }
        ui.onNode(follow).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.account_unfollow)).assertDoesNotExist()
        bell.assertIsDisplayed().assertHasClickAction().performClick()
        detailUnsubscribeConfirmation("Nova")
        ui.runOnIdle { check(changes == 1) }
        pressDialogBack(isDialog())
        ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle { check(changes == 1) }
        bell.performClick()
        detailUnsubscribeConfirmation("Nova").performClick()
        ui.runOnIdle { check(opened.isEmpty() && changes == 2); available.value = false }
        ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        ui.onNode(follow).assertDoesNotExist()
        bell.assertDoesNotExist()
        ui.onNodeWithText("Nova").performClick()
        ui.runOnIdle { check(opened == "model:Nova" && changes == 2) }
    }

    @Test fun detailArtistsFoldOnlyRuleRowsAndResetExpansionWithoutDuplicatingMetadata() {
        val data = androidx.compose.runtime.mutableStateOf(Detail(Video(Site.HANIME, "42", "Offline", ""),
            emptyList(), artists = listOf("Nova", "Blue", "Green", "Amber"), tags = listOf("North")))
        val opened = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    VideoArtists(data.value) { kind, name -> check(kind == "model"); opened.add(name) }
                    VideoMetadata(data.value) { _, _ -> error("Unexpected metadata click") }
                }
            }
        }
        val expand = ui.onNodeWithTag("detail-artists-expand")
        for (site in listOf(Site.HANIME, Site.R34)) {
            ui.runOnIdle { data.value = data.value.copy(video = data.value.video.copy(site = site, id = "42")) }
            val section = hasTestTag("detail-artists")
            ui.onAllNodes(section).assertCountEquals(1)
            for (name in listOf("Nova", "Blue", "Green")) {
                ui.onAllNodesWithText(name).assertCountEquals(1)
                ui.onNode(hasText(name) and hasAnyAncestor(section)).assertHasClickAction().assertIsDisplayed()
            }
            if (site == Site.R34) {
                ui.onNodeWithText("Amber").assertDoesNotExist()
                expand.assertIsDisplayed().performClick()
            } else expand.assertDoesNotExist()
            ui.onAllNodesWithText("Amber").assertCountEquals(1)
            ui.onNode(hasText("Amber") and hasAnyAncestor(section)).performScrollTo().performClick()
            ui.runOnIdle { check(opened == listOf("Amber")); opened.clear() }
            if (site == Site.HANIME) continue
            expand.performScrollTo().performClick()
            ui.onNodeWithText("Amber").assertDoesNotExist()
            expand.performClick()
            ui.onNodeWithText("Amber").assertExists()
            ui.runOnIdle { data.value = data.value.copy(video = data.value.video.copy(id = "43")) }
            ui.onNodeWithText("Amber").assertDoesNotExist()
            expand.assertExists()
        }
    }

    @Test fun detailBellFollowsOnlyTheMatchingCollection() {
        val category = com.hanestl.flule34.network.DiscoveryItem("1", "Blue", "/categories/blue/", "category")
        val artist = com.hanestl.flule34.network.DiscoveryItem("2", "Nova", "/models/nova/", "model",
            thumbnail = "android.resource://android/${android.R.drawable.ic_menu_camera}")
        val data = Detail(Video(Site.R34, "42", "Offline", ""), emptyList(), categories = listOf(category.title),
            artists = listOf(artist.title), collections = listOf(category, artist))
        val marks = com.hanestl.flule34.account.CollectionMarks()
        marks.confirm(artist.path, true)
        var opened: com.hanestl.flule34.network.DiscoveryItem? = null
        var writes = 0
        ui.setContent {
            OfflineReviewTheme {
                Column {
                    VideoArtists(data, openCollection = { opened = it }, collectionSubscription = { item ->
                        check(item == artist)
                        com.hanestl.flule34.account.ArtistSubscription(marks.subscribed(item.path), false) {
                            writes++
                            marks.confirm(item.path, false)
                        }
                    }) { _, _ -> error("Unexpected search") }
                    VideoMetadata(data, marks = marks) { _, _ -> error("Unexpected search") }
                }
            }
        }
        val bell = unsubscribe(artist.title)
        ui.onNode(bell).assertIsDisplayed().assertHasClickAction()
        ui.onNode(unsubscribe(category.title)).assertDoesNotExist()
        ui.onNodeWithText(artist.title).performClick()
        ui.runOnIdle { check(opened == artist && writes == 0) }
        ui.onNode(isDialog()).assertDoesNotExist()
        val avatar = ui.onNodeWithTag("metadata-avatar-model", useUnmergedTree = true)
        avatar.assertIsDisplayed().assertHeightIsEqualTo(36.dp)
        ui.onNodeWithTag("metadata-avatar-category", useUnmergedTree = true).assertDoesNotExist()
        captureOfflineReview("detail-subscribed")
        ui.onNode(bell).performClick()
        val confirm = detailUnsubscribeConfirmation(artist.title)
        ui.runOnIdle { check(writes == 0) }
        confirm.performClick()
        ui.runOnIdle { check(writes == 1 && !marks.subscribed(artist.path)) }
        ui.onNode(bell).assertDoesNotExist()
        avatar.assertIsDisplayed().assertHeightIsEqualTo(36.dp)
    }

    @Test fun followPickerDoesNotOfferSubscribeForAnUnseenPage() {
        val first = com.hanestl.flule34.account.FollowTarget("model", "1", "One", "/models/one/")
        val second = first.copy(id = "2", name = "Two", path = "/models/two/")
        var retry = false
        var writes = 0
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.FollowPicker(listOf(first, second), load = { page ->
                    if (retry && page > 1) emptyList() else listOf(CollectionItem(first.id, first.name, first.path))
                }, write = { target, enable -> check(target == second && enable); writes++ }, close = {})
            }
        }
        val again = hasText(app.getString(R.string.account_retry))
        val subscribe = hasText(app.getString(R.string.account_follow))
        val firstBell = unsubscribe(first.name)
        awaitNode(again)
        ui.onNode(subscribe).assertDoesNotExist()
        ui.onNode(firstBell).assertIsDisplayed()
        ui.onNode(unsubscribe(second.name)).assertDoesNotExist()
        ui.runOnIdle { check(writes == 0); retry = true }
        ui.onNode(again).performClick()
        awaitNode(subscribe)
        ui.onNode(subscribe).performClick()
        ui.runOnIdle { check(writes == 1) }
        ui.onNode(firstBell).assertIsDisplayed()
        ui.onNode(unsubscribe(second.name)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.account_unfollow)).assertDoesNotExist()
    }

    @Test fun ruleCollectionRetriesLookupBeforeOfferingUnfollow() {
        val target = com.hanestl.flule34.account.FollowTarget("model", "7", "Nova", "/models/nova/")
        var retry = false
        var intended: Boolean? = null
        ui.setContent {
            OfflineReviewTheme {
                Column {
                    com.hanestl.flule34.account.CollectionFollowRow(target, true, false, load = { page ->
                        if (!retry) throw java.io.IOException("Offline")
                        if (page == 1) listOf(CollectionItem("1", "Other", "/models/other/"))
                        else listOf(CollectionItem("7", "Nova", target.path))
                    }) { intended = it }
                }
            }
        }
        val retryLabel = hasText(app.getString(R.string.account_retry))
        awaitNode(retryLabel)
        ui.onNodeWithText(app.getString(R.string.account_follow)).assertDoesNotExist()
        ui.runOnIdle { check(intended == null); retry = true }
        ui.onNode(retryLabel).performClick()
        val unfollow = unsubscribe(target.name)
        awaitNode(unfollow)
        ui.onNodeWithText(app.getString(R.string.account_unfollow)).assertDoesNotExist()
        ui.onNode(unfollow).assertHasClickAction().performClick()
        val confirm = detailUnsubscribeConfirmation(target.name)
        ui.runOnIdle { check(intended == null) }
        confirm.performClick()
        ui.runOnIdle { check(intended == false) }
    }

    @Test fun ruleMetadataOpensCollectionAndReturnsDirectlyToDetail() {
        val item = com.hanestl.flule34.network.DiscoveryItem("7", "Sample / 分类 & 50%", "/categories/sample/", "category",
            thumbnail = "data:image/png;base64,AA==")
        val data = Detail(Video(Site.R34, "42", "Offline", ""), emptyList(),
            categories = listOf(item.title), collections = listOf(item))
        var exits = 0
        ui.setContent {
            OfflineReviewTheme {
                val nav = rememberNavController()
                NavHost(nav, "detail", Modifier.fillMaxSize()) {
                    composable("detail") {
                        VideoMetadata(data, openCollection = { nav.openCollection(it) }) { _, _ -> error("Unexpected search") }
                    }
                    composable(collectionRoute) { page ->
                        val restored = page.collectionItem()
                        check(restored == item)
                        val state = androidx.compose.runtime.remember(page) { FeedState().apply { open(restored) } }
                        val back = rememberFeedBack(state) { exits++; nav.popBackStack() }
                        Column {
                            com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.collectionFilters, back, {}, {}) {}
                        }
                    }
                }
            }
        }
        ui.onNodeWithText(item.title).performClick()
        val open = hasText(app.getString(R.string.vdetail_open_collection, app.getString(R.string.feed_category)))
        awaitNode(open)
        ui.onNode(open).performClick()
        val back = hasContentDescription(app.getString(R.string.feed_back))
        awaitNode(back)
        ui.waitForIdle()
        ui.onNodeWithText(item.title).assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        if (!app.prefs.getBoolean("blurThumbnails", false)) {
            val avatar = ui.onAllNodesWithTag("site-avatar-fallback", useUnmergedTree = true)
            ui.waitUntil(5000) { avatar.fetchSemanticsNodes().size == 1 }
            avatar[0].assertWidthIsEqualTo(34.dp).assertHeightIsEqualTo(34.dp)
        }
        captureOfflineReview("detail-collection-title")
        ui.onNode(back).performClick()
        ui.waitForIdle()
        ui.onNode(back).assertDoesNotExist()
        ui.runOnIdle { check(exits == 1) }
        ui.onNodeWithText(item.title).assertIsDisplayed()
    }

    @Test fun metadataRowsDoNotOverlapInsideDetailGrid() {
        val tag = "First line\nSecond line"
        val detail = Detail(Video(Site.R34, "42", "Demo", ""), emptyList(),
            categories = listOf("Category sample"), tags = listOf(tag), artists = listOf("Artist sample"))
        ui.setContent {
            OfflineReviewTheme {
                DetailOverview(androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState(),
                    emptyList(), 2, false, false, {}, {}) {
                    item(span = androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan.FullLine) {
                        VideoArtists(detail) { _, _ -> }
                    }
                    item(span = androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan.FullLine) {
                        VideoMetadata(detail) { _, _ -> }
                    }
                }
            }
        }
        fun bounds(label: String) = ui.onNodeWithText(label).getUnclippedBoundsInRoot()
        val category = bounds("Category sample")
        val wrapped = bounds(tag)
        val artist = bounds("Artist sample")
        check(artist.bottom < category.top && category.bottom < wrapped.top)
        check(wrapped.bottom - wrapped.top > category.bottom - category.top)
    }

    @Test fun metadataCountsAreDisplayOnly() {
        val item = com.hanestl.flule34.network.DiscoveryItem("7", "Nova", "/models/nova/", "model", upScore = 12)
        val sample = Detail(Video(Site.R34, "42", "Sample", ""), emptyList(),
            artists = listOf(item.title), collections = listOf(item))
        val current = androidx.compose.runtime.mutableStateOf(sample)
        var query = ""
        ui.setContent {
            OfflineReviewTheme {
                Column {
                    VideoArtists(current.value) { _, name -> query = name }
                    VideoMetadata(current.value) { _, name -> query = name }
                }
            }
        }
        ui.onNodeWithText("Nova · ↑12 ↓0").assertIsDisplayed()
        captureOfflineReview("detail-votes")
        ui.runOnIdle {
            current.value = Detail(Video(Site.HANIME, "51", "Sample", ""), emptyList(),
                tags = listOf("North", "South"), tagCounts = mapOf("North" to 24))
        }
        ui.onNodeWithText("（24）", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("（0）", useUnmergedTree = true).assertDoesNotExist()
        captureOfflineReview("detail-tag-counts")
        ui.onNodeWithText("North").performClick()
        ui.runOnIdle { check(query == "North") }
    }

    @Test fun metadataGroupsExpandIndependently() {
        val longName = "Sample artist with a long name ".repeat(4).trim()
        val sample = Detail(Video(Site.R34, "42", "Sample", ""), emptyList(),
            categories = (1..6).map { "C$it" } + listOf(" C1 ", " "),
            tags = (1..7).map { "T$it" }, artists = listOf("Nova", longName))
        val current = androidx.compose.runtime.mutableStateOf(sample)
        val queries = mutableListOf<Pair<String, String>>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.wrapContentWidth().width(320.dp).verticalScroll(rememberScrollState())) {
                    VideoArtists(current.value) { kind, name -> queries.add(kind to name) }
                    VideoMetadata(current.value) { kind, name -> queries.add(kind to name) }
                }
            }
        }
        ui.onNodeWithText("C6").assertDoesNotExist()
        ui.onNodeWithText("T6").assertDoesNotExist()
        val moreCategories = hasText(app.resources.getQuantityString(R.plurals.vdetail_more, 1, 1))
        val moreTags = hasText(app.resources.getQuantityString(R.plurals.vdetail_more, 2, 2))
        ui.onNode(moreCategories).performScrollTo().assertIsDisplayed()
        ui.onNode(moreTags).performScrollTo().assertIsDisplayed()
        val artist = ui.onNodeWithText(longName).performScrollTo().getUnclippedBoundsInRoot()
        assertFullLabel(longName, "detail-artist-320dp")
        val root = ui.onRoot().getUnclippedBoundsInRoot()
        check(artist.right <= root.right - 15.dp && artist.right - artist.left <= 561.dp)
        captureOfflineReview("detail-metadata")
        ui.onNode(moreCategories).performScrollTo().performClick()
        ui.onNodeWithText("C6").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("T6").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.vdetail_collapse)).performScrollTo().performClick()
        ui.onNodeWithText("C6").assertDoesNotExist()
        ui.onNode(moreTags).performScrollTo().performClick()
        ui.onNodeWithText("T7").performScrollTo().performClick()
        ui.onNodeWithText("Nova").performScrollTo().performClick()
        ui.runOnIdle {
            check(queries == listOf("category" to "C6", "tag" to "T7", "model" to "Nova"))
            current.value = sample.copy(video = sample.video.copy(id = "43"))
        }
        ui.onNodeWithText("T7").assertDoesNotExist()
        ui.onNode(moreTags).assertExists()
    }

    @Test fun accountVideosFollowLayoutPreviewAndFullWidthFooter() {
        val first = Video(Site.HANIME, "1", "Sample one", "", views = "1200", rating = 92)
        val entries = listOf(first, first.copy(id = "2", title = "Sample two"))
        val columns = mutableIntStateOf(1)
        val hidden = androidx.compose.runtime.mutableStateOf(false)
        var opened: Video? = null
        var previewed: Video? = null
        ui.setContent {
            OfflineReviewTheme {
                ShelfVideoGrid(entries, columns.intValue, hidden.value, true, Shelf.PLAYLISTS,
                    { opened = it }, { error("Unexpected detail route") }, { previewed = it }, null) {
                    androidx.compose.material3.Text("Offline footer", Modifier.fillMaxWidth())
                }
            }
        }
        val covers = ui.onAllNodesWithTag("feed-cover")
        val width = covers[0].fetchSemanticsNode().boundsInRoot.width
        ui.onAllNodesWithText("1.2K")[0].assertIsDisplayed()
        captureOfflineReview("account-grid-single")
        ui.runOnIdle { columns.intValue = 2 }
        val a = covers[0].fetchSemanticsNode().boundsInRoot
        val b = covers[1].fetchSemanticsNode().boundsInRoot
        check(a.width < width * .6f && a.right <= b.left && a.top == b.top)
        val footer = ui.onNodeWithText("Offline footer").fetchSemanticsNode().boundsInRoot
        check(footer.width >= width && footer.top >= b.bottom)
        captureOfflineReview("account-grid-double")
        covers[1].performTouchInput { longClick(durationMillis = 1100) }
        ui.runOnIdle { check(previewed == entries.last() && opened == null); hidden.value = true }
        covers[0].assert(!SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick))
        covers[0].performClick()
        ui.runOnIdle { check(opened == first) }
    }

    @Test fun favoritesMenuRoutesRemovalOnlyToShelfConfirmation() {
        check(app.packageName.endsWith(".nativedebug"))
        val visible = androidx.compose.runtime.mutableStateOf(true)
        var requests = 0
        ui.setContent {
            MaterialTheme {
                if (visible.value) VideoActions(Video(Site.R34, "1", "Sample", ""), {},
                    loadDetail = { _, item -> Detail(item, emptyList()) }, signedIn = false,
                    removeFromLibrary = { requests++ }, removeLabel = R.string.card_unfavorite) { visible.value = false }
            }
        }
        val remove = app.getString(R.string.card_unfavorite)
        awaitNode(hasText(remove))
        ui.onAllNodes(hasText(app.getString(R.string.account_favorites)) and hasAnyAncestor(hasTestTag("menu-site"))).assertCountEquals(0)
        val share = ui.onNodeWithText(app.getString(R.string.haru_share)).getUnclippedBoundsInRoot()
        check(share.bottom <= ui.onNodeWithText(remove).getUnclippedBoundsInRoot().top)
        ui.onNodeWithText(remove).performScrollTo().performClick()
        ui.runOnIdle { check(!visible.value && requests == 1) }
    }

    @Test fun hanimePlaylistOpensDetailsAndSearchesWithoutSubmit() {
        val calls = mutableListOf<Int>()
        val child = CollectionItem("sample", "Offline", "/sample/")
        var opened: Video? = null
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    ShelfContents(accountApi(Site.HANIME), Shelf.PLAYLISTS, child, {}, { opened = it }) { page, _ ->
                        calls.add(page)
                        val title = if (page == 4) "Match" else "Offline $page"
                        Page(videos = (1..8).map { Video(Site.HANIME, "$page:$it", "$title #$it", "") })
                    }
                }
            }
        }
        awaitNode(hasText("Offline 1 #1"))
        ui.onNodeWithContentDescription(app.getString(R.string.queue_start)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.playlist_search)).assertIsDisplayed()
        captureOfflineReview("hanime-playlist-feed")
        ui.onAllNodesWithTag("feed-cover")[0].performClick()
        ui.runOnIdle { check(opened?.id == "1:1" && opened.site == Site.HANIME) }
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("Match")
        awaitNode(hasText("Match #1"))
        ui.runOnIdle { check(calls.take(4) == (1..4).toList()) }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
        awaitNode(hasText(app.getString(R.string.shelf_default_order)))
        ui.onNodeWithContentDescription(app.getString(R.string.feed_votes)).assertDoesNotExist()
    }

    @Test fun queueInitialRetryAndManualEndKeepCurrentEpisode() {
        val videos = List(2) { Video(Site.R34, "$it", "Episode $it", "") }
        val initial = kotlinx.coroutines.CompletableDeferred<Unit>()
        val switching = kotlinx.coroutines.CompletableDeferred<Unit>()
        val end = androidx.compose.runtime.mutableStateOf(false)
        val loads = mutableListOf<String>()
        var pages = 0
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistDialog(videos, videos.first(), end.value,
                    { pages++; end.value = true }, { error("Queue closed") }, "Offline playlist",
                    modePrefs = null, loadDetail = { video ->
                        loads.add(video.id)
                        if (loads.size == 1) { initial.await(); error("Offline failure") }
                        if (video == videos.last()) switching.await()
                        Detail(video, emptyList(), description = "Info ${video.id}")
                    })
            }
        }
        val next = ui.onNodeWithContentDescription(app.getString(R.string.queue_next))
        awaitNode(hasTestTag("queue-initial-loading"))
        next.assertDoesNotExist()
        initial.complete(Unit)
        awaitNode(hasText(app.getString(R.string.queue_load_failed)))
        next.assertDoesNotExist()
        capturePlaylistOverlay("queue-initial-error", isDialog())
        ui.onNodeWithText(app.getString(R.string.haru_retry)).performClick()
        awaitNode(hasText("Info 0"))
        val noSource = ui.onNodeWithText(app.getString(R.string.player_no_source))
        noSource.assertIsDisplayed()
        next.performClick()
        awaitNode(hasTestTag("queue-switching"))
        noSource.assertDoesNotExist()
        next.assertIsNotEnabled()
        ui.onNodeWithText("1/2").assertIsDisplayed()
        capturePlaylistOverlay("queue-switching", isDialog())
        switching.complete(Unit)
        awaitNode(hasText("Info 1"))
        ui.onNodeWithTag("queue-switching").assertDoesNotExist()
        noSource.assertIsDisplayed()
        ui.onNodeWithTag("queue-mode").performClick()
        ui.onNodeWithTag("queue-mode-STOP").performClick()
        val message = hasText(app.getString(R.string.queue_last))
        repeat(2) { attempt ->
            next.assertIsEnabled().performClick()
            awaitNode(message)
            ui.onNodeWithText("2/2").assertIsDisplayed()
            ui.runOnIdle { check(pages == 1 && loads == listOf("0", "0", "1")) }
            if (attempt == 0) {
                capturePlaylistOverlay("queue-last", isDialog())
                ui.mainClock.advanceTimeBy(5_000L)
                ui.waitUntil(5000) { ui.onAllNodes(message).fetchSemanticsNodes().isEmpty() }
            }
        }
        ui.onNodeWithTag("queue-mode").performClick()
        ui.onNodeWithTag("queue-mode-ALL").performClick()
        next.performClick()
        awaitNode(hasText("Info 0"))
        ui.onNode(message).assertDoesNotExist()
        ui.runOnIdle { check(pages == 1 && loads.size == 3) }
    }

    @Test fun failedQueueSelectionKeepsPlayingAndRetriesTheSelectedEpisode() {
        val videos = List(3) { Video(Site.R34, "$it", "Episode $it", "") }
        val loads = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistDialog(videos, videos.first(), true, { error("Unexpected page") },
                    { error("Queue closed") }, title = "Offline playlist", modePrefs = null, loadDetail = { video ->
                        loads.add(video.id)
                        if (video.id == "2" && loads.size == 2) error("Offline failure")
                        Detail(video, emptyList(), description = "Info ${video.id}")
                    })
            }
        }
        awaitNode(hasText("Info 0"))
        fun selectEpisode(id: Int) {
            ui.onNodeWithTag("queue-list-tab").performClick()
            ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("queue-items"))).performScrollToIndex(id)
            ui.onNodeWithTag("queue-entry-$id").performScrollTo().performClick()
            ui.onNodeWithTag("queue-list-tab").assertIsSelected()
            ui.onNodeWithTag("queue-info-tab").performClick()
        }
        selectEpisode(2)
        val failure = hasText(app.getString(R.string.queue_load_failed))
        awaitNode(failure)
        ui.onNodeWithText("Info 0").assertExists()
        ui.onNodeWithText("1/3").assertExists()
        capturePlaylistOverlay("queue-switch-failure", isDialog())
        ui.onNodeWithText(app.getString(R.string.haru_retry)).performClick()
        awaitNode(hasText("Info 2"))
        ui.onNode(failure).assertDoesNotExist()
        ui.onNodeWithText("3/3").assertExists()
        selectEpisode(0)
        awaitNode(hasText("Info 0"))
        ui.runOnIdle { check(loads == listOf("0", "2", "2")) }
    }

    @Test fun queueCollectionsReturnToSameEpisodeWithoutReloading() {
        val videos = listOf(Video(Site.R34, "11", "First", ""),
            Video(Site.R34, "12", "Second", "", duration = "01:23", rating = 95))
        val items = listOf(
            com.hanestl.flule34.network.DiscoveryItem("1", "Sample category", "/categories/sample/", "category"),
            com.hanestl.flule34.network.DiscoveryItem("2", "Sample tag", "/tags/sample/", "tag"),
            com.hanestl.flule34.network.DiscoveryItem("3", "Sample artist", "/models/sample/", "model"),
            com.hanestl.flule34.network.DiscoveryItem("4", "Sample creator", "/members/4/videos/", "channel"),
        )
        val loaded = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistDialog(videos, videos.first(), true, { error("Unexpected page") },
                    { error("Queue closed") }, title = "Offline playlist", modePrefs = null, loadDetail = { video ->
                        loaded.add(video.id)
                        Detail(video, emptyList(), description = "Summary ${video.id}", collections = items.take(3),
                            uploaderId = "4", uploader = items.last().title, uploaderVerified = true)
                    }) { nav ->
                    composable(collectionRoute) { page ->
                        val opened = page.collectionItem()
                        check(opened in items)
                        androidx.compose.material3.TextButton(onClick = { nav.popBackStack() }) { Text("Back ${opened.id}") }
                    }
                }
            }
        }
        awaitNode(hasText("Summary 11"))
        ui.onNodeWithContentDescription(app.getString(R.string.queue_next)).assertIsDisplayed().performClick()
        awaitNode(hasText("Summary 12"))
        val repeatList = app.getString(R.string.queue_all)
        ui.onNodeWithTag("queue-mode").assertIsDisplayed().performClick()
        ui.onNodeWithTag("queue-mode-ALL").performClick()
        ui.onNodeWithText("01:23").assertExists()
        capturePlaylistOverlay("queue-overview", isDialog())
        for (item in items) {
            ui.onNodeWithText(item.title).performScrollTo().assertIsDisplayed()
            if (item == items.last()) capturePlaylistOverlay("queue-collections", isDialog())
            ui.onNodeWithText(item.title).performClick()
            awaitNode(hasText("Back ${item.id}"))
            ui.onNodeWithText("Back ${item.id}").performClick()
            awaitNode(hasText("2/2"))
            ui.waitForIdle()
            ui.onNodeWithText("Second").assertExists()
            ui.onNodeWithText(repeatList).assertIsDisplayed()
            ui.runOnIdle { check(loaded == listOf("11", "12")) }
        }
    }

    @Test fun rulePlaylistKeepsQueueAndFindsMatchesBeyondFiveExtraPages() {
        val calls = mutableListOf<Int>()
        val child = CollectionItem("sample", "Offline", "/sample/")
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    ShelfContents(accountApi(Site.R34), Shelf.PLAYLISTS, child, {}, {}) { page, _ ->
                        calls.add(page)
                        check(page <= 8)
                        if (page > 7) Page() else Page(videos = listOf(Video(Site.R34, "$page",
                            if (page == 7) "Found it" else "Offline $page", "")))
                    }
                }
            }
        }
        awaitNode(hasText("Offline 1"))
        val play = ui.onNodeWithContentDescription(app.getString(R.string.queue_start))
        play.assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText(app.getString(R.string.libscope_rule_playlist_search)).assertIsDisplayed()
        captureOfflineReview("rule-playlist-queue")
        ui.onNode(hasSetTextAction()).performTextReplacement("Found it")
        awaitNode(hasText("Found it") and !hasSetTextAction())
        ui.runOnIdle { check(calls.take(7) == (1..7).toList()) }
        ui.waitUntil(5000) { calls.size == 8 }
        play.assertIsEnabled()
        ui.onNode(hasSetTextAction()).performTextClearance()
        awaitNode(hasText("Offline 1"))
        play.assertIsEnabled()
    }

    @Test fun emptyVideoShelvesKeepTheirOwnMessageWhenSearching() {
        val cases = listOf(
            Triple(Site.R34, Shelf.HISTORY, R.string.libscope_empty_rule_history),
            Triple(Site.R34, Shelf.FAVORITES, R.string.libscope_empty_favorites),
            Triple(Site.HANIME, Shelf.HISTORY, R.string.libscope_empty_han_history),
            Triple(Site.HANIME, Shelf.LIKES, R.string.libscope_empty_likes),
            Triple(Site.HANIME, Shelf.SAVED, R.string.libscope_empty_saved),
        )
        val index = mutableIntStateOf(0)
        ui.setContent {
            OfflineReviewTheme {
                val (site, shelf) = cases[index.intValue]
                androidx.compose.runtime.key(site, shelf) {
                    Column(Modifier.fillMaxSize()) {
                        ShelfContents(accountApi(site), shelf, null, {}, {}) { page, _ ->
                            check(page == 1)
                            Page()
                        }
                    }
                }
            }
        }
        cases.forEachIndexed { i, (site, shelf, id) ->
            ui.runOnIdle { index.intValue = i }
            val message = app.getString(id)
            awaitNode(hasText(message))
            val bounds = ui.onNodeWithText(message).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val root = ui.onRoot().fetchSemanticsNode().boundsInRoot
            check(kotlin.math.abs(bounds.center.x - root.center.x) <= 2f)
            captureOfflineReview("empty-${site.name.lowercase()}-${shelf.name.lowercase()}")
            ui.onNode(hasSetTextAction()).performTextReplacement("Offline")
            ui.onNodeWithText(message).assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.libscope_filtered_empty)).assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.libscope_loaded_empty)).assertDoesNotExist()
        }
    }

    @Test fun hanimeHistoryReloadsOnlyWhenCrossingTheSiteOrderBoundary() {
        var firstPages = 0
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    ShelfContents(accountApi(Site.HANIME), Shelf.HISTORY, null, {}, {}) { page, sort ->
                        check(sort == "latest")
                        if (page != 1) Page() else {
                            firstPages++
                            Page(videos = listOf(Video(Site.HANIME, "1", "Sample $firstPages", "", rating = 95)))
                        }
                    }
                }
            }
        }
        fun applyOrder(label: Int) {
            ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
            val sheet = hasText(app.getString(R.string.libscope_filter_videos))
            awaitNode(sheet)
            ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performScrollTo().performClick()
            val title = if (label == R.string.libscope_recent_history) app.getString(label)
                else app.getString(R.string.shelf_loaded_order, app.getString(label))
            ui.onNodeWithText(title).performClick()
            ui.onNodeWithText(app.getString(R.string.feed_apply)).performScrollTo().performClick()
            ui.waitUntil(5000) { ui.onAllNodes(sheet).fetchSemanticsNodes().isEmpty() }
        }
        awaitNode(hasText("Sample 1"))
        applyOrder(R.string.playlist_title)
        awaitNode(hasText("Sample 2"))
        applyOrder(R.string.feed_highest_rated)
        ui.runOnIdle { check(firstPages == 2) }
        ui.onNodeWithText("Sample 2").assertIsDisplayed()
        applyOrder(R.string.libscope_recent_history)
        awaitNode(hasText("Sample 3"))
        ui.runOnIdle { check(firstPages == 3) }
    }

    @Test fun hanimeHistoryAppliesServerOrderWithoutClearingSearchOrRating() {
        val calls = mutableListOf<Pair<Int, String>>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    ShelfContents(accountApi(Site.HANIME), Shelf.HISTORY, null, {}, {}) { page, sort ->
                        calls.add(page to sort)
                        if (page > 1) Page() else Page(videos = listOf(
                            Video(Site.HANIME, "1", "Sample $sort", "", rating = 95)))
                    }
                }
            }
        }
        awaitNode(hasText("Sample latest"))
        ui.onNode(hasSetTextAction()).performTextReplacement("Sample")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
        awaitNode(hasText(app.getString(R.string.libscope_recent_history)))
        ui.onNodeWithContentDescription(app.getString(R.string.feed_votes)).assertDoesNotExist()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.account_popular)).performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_rating)).performScrollTo().performClick()
        ui.onNodeWithText("80%").performClick()
        ui.runOnIdle { check(calls.none { it.second == "popular" }) }
        ui.onNodeWithText(app.getString(R.string.feed_apply)).performScrollTo().performClick()
        awaitNode(hasText("Sample popular"))
        ui.onNode(hasSetTextAction()).assertTextContains("Sample")
        ui.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
        ui.runOnIdle { check(calls.filter { it.first == 1 } == listOf(1 to "latest", 1 to "popular")) }
        captureOfflineReview("hanime-history-popular")
    }

    @Test fun shelfClearSearchAndResetFiltersKeepEachOtherIndependent() {
        val initial = com.hanestl.flule34.account.PlaylistFilter(query = "Sample", minRating = 80, minVotes = 5)
        val selected = androidx.compose.runtime.mutableStateOf(initial)
        var submitted = 0
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.wrapContentWidth().width(320.dp)) {
                    com.hanestl.flule34.account.PlaylistSearch(selected.value, true, { selected.value = it },
                        onSubmit = { submitted++ })
                }
            }
        }
        val clear = ui.onNodeWithContentDescription(app.getString(R.string.libscope_clear_search))
        val badge = ui.onNodeWithText("2", useUnmergedTree = true)
        val field = ui.onNode(hasSetTextAction()).assertHeightIsEqualTo(48.dp)
        field.performClick().performImeAction()
        field.assertIsNotFocused()
        ui.runOnIdle { check(submitted == 1) }
        badge.assertIsDisplayed()
        clear.performClick()
        field.assertHeightIsEqualTo(48.dp)
        ui.runOnIdle { check(submitted == 1 && selected.value == initial.copy(query = "")) }
        clear.assertDoesNotExist()
        badge.assertIsDisplayed()
        ui.onNode(hasSetTextAction()).performTextReplacement("Other")
        captureOfflineReview("shelf-search-badge")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
        val title = app.getString(R.string.libscope_filter_videos)
        val reset = app.getString(R.string.feed_reset)
        awaitNode(hasText(title))
        ui.onNodeWithText(reset).performScrollTo().performClick()
        ui.runOnIdle { check(selected.value == initial.copy(query = "Other")) }
        pressDialogBack(isDialog())
        ui.waitUntil(5000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
        badge.assertIsDisplayed()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
        awaitNode(hasText(title))
        ui.onNodeWithText("80%").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(reset).performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.feed_apply)).performScrollTo().performClick()
        ui.runOnIdle { check(selected.value == initial.resetFilters().copy(query = "Other")) }
        ui.onNode(hasSetTextAction()).assertTextContains("Other")
        badge.assertDoesNotExist()
        clear.assertIsDisplayed()
    }

    @Test fun shortShelfShowsInitialProgressAndRetriesBeforeFillingThreePages() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    ShelfContents(accountApi(Site.HANIME), Shelf.LIKES, null, {}, {}) { page, _ ->
                        calls.add(page)
                        if (calls.size == 1) {
                            gate.await()
                            throw java.io.IOException("Offline")
                        }
                        if (page > 3) Page() else Page(videos = listOf(Video(Site.HANIME, "$page", "Offline $page", "")))
                    }
                }
            }
        }
        awaitNode(hasTestTag("shelf-loading"))
        ui.onNodeWithText(app.getString(R.string.libscope_empty_likes)).assertDoesNotExist()
        gate.complete(Unit)
        awaitNode(hasText(app.getString(R.string.account_failure)))
        ui.onNodeWithTag("shelf-loading").assertDoesNotExist()
        captureOfflineReview("shelf-first-error")
        ui.onNodeWithText(app.getString(R.string.account_retry)).assertIsDisplayed().performClick()
        awaitNode(hasText("Offline 1"))
        ui.waitUntil(5000) { calls.size >= 4 }
        ui.runOnIdle { check(calls.take(4) == listOf(1, 1, 2, 3)) }
        ui.onNodeWithText(app.getString(R.string.account_failure)).assertDoesNotExist()
    }

    @Test fun filteredShelfDistinguishesUnsearchedPagesFromFinalNoMatches() {
        val calls = mutableListOf<Int>()
        val partial = app.getString(R.string.libscope_loaded_empty)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val empty = app.getString(R.string.libscope_filtered_empty)
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    ShelfContents(accountApi(Site.R34), Shelf.HISTORY, null, {}, {}) { number, _ ->
                        calls.add(number)
                        if (number == 4) gate.await()
                        if (number > 7) Page() else Page(videos = (1..8).map { index ->
                            val title = when {
                                number == 7 -> "Match $index"
                                index == 1 -> "Offline $number"
                                else -> "Other $number:$index"
                            }
                            Video(Site.R34, "$number:$index", title, "")
                        })
                    }
                }
            }
        }
        awaitNode(hasText("Offline 1"))
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("Match")
        awaitNode(hasText(partial))
        ui.waitUntil(5000) { calls.size == 4 }
        ui.onNodeWithText(empty).assertDoesNotExist()
        captureOfflineReview("shelf-search-partial")
        gate.complete(Unit)
        awaitNode(hasTestTag("feed-cover"))
        ui.onNodeWithText(partial).assertDoesNotExist()
        field.performTextReplacement("Absent")
        awaitNode(hasText(empty))
        ui.onNodeWithText(partial).assertDoesNotExist()
        ui.runOnIdle { check(calls == (1..8).toList()) }
        captureOfflineReview("shelf-search-empty")
        ui.onNodeWithText(app.getString(R.string.empty_clear_filters)).performClick()
        awaitNode(hasText("Offline 1"))
    }

    @Test fun shelfScrollLoadsNearBottomButNotOnLayoutOrBackwardMovement() {
        val entries = (1..60).map { Video(Site.R34, it.toString(), "Offline $it", "") }
        var requests = 0
        ui.setContent {
            OfflineReviewTheme {
                ShelfVideoGrid(entries, 2, false, false, Shelf.HISTORY, {}, {}, {}, null,
                    onNearEnd = { requests++ }) { Text("Footer") }
            }
        }
        val grid = ui.onNode(hasScrollToIndexAction())
        grid.performScrollToIndex(4)
        ui.runOnIdle { check(requests == 0) }
        grid.performScrollToIndex(59)
        ui.waitUntil(5000) { requests > 0 }
        val atEnd = ui.runOnIdle { requests }
        grid.performScrollToIndex(0)
        ui.runOnIdle { check(requests == atEnd) }
    }

    @Test fun accountRetryKeepsFirstPageAndStopsOnDuplicatePage() {
        val calls = mutableListOf<Int>()
        val first = CollectionItem("1", "Offline first", "/members/1/")
        val second = CollectionItem("2", "Offline second", "/members/2/")
        val retry = app.getString(R.string.account_retry)
        ui.setContent {
            MaterialTheme {
                Column {
                    ShelfContents(accountApi(Site.R34), Shelf.FOLLOWING, null, {}, {}) { page, _ ->
                        calls.add(page)
                        when {
                            page == 1 -> Page(items = listOf(first, first))
                            calls.size == 2 -> throw java.io.IOException("Offline retry")
                            page == 2 -> Page(items = listOf(first, second))
                            else -> Page(items = listOf(second))
                        }
                    }
                }
            }
        }
        val footer = hasTestTag("shelf-append-error")
        awaitNode(footer)
        ui.onNodeWithText(app.getString(R.string.shelf_append_failed)).assertIsDisplayed()
        val firstBounds = ui.onNodeWithText(first.name).assertIsDisplayed().getUnclippedBoundsInRoot()
        check(ui.onNode(footer).getUnclippedBoundsInRoot().top >= firstBounds.bottom)
        ui.onNode(hasText(retry) and hasAnyAncestor(footer)).assertIsDisplayed().performClick()
        awaitNode(hasText(second.name))
        ui.onNodeWithText(first.name).assertIsDisplayed()
        ui.waitUntil(5000) { calls.size == 4 }
        ui.onNodeWithText(second.name).assertIsDisplayed()
        ui.runOnIdle { check(calls == listOf(1, 2, 2, 3)) { calls.toString() } }
    }

    @Test fun accountHistoryKeepsGridBelowSearch() {
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.R34), Shelf.HISTORY, {}) { _, page, _ ->
                    if (page == 1) Page(videos = listOf(Video(Site.R34, "1", "Offline", ""))) else Page()
                }
            }
        }
        awaitNode(hasTestTag("feed-cover"))
        val search = ui.onNode(hasSetTextAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
        val cover = ui.onNodeWithTag("feed-cover").assertIsDisplayed().getUnclippedBoundsInRoot()
        check(cover.top >= search.bottom)
    }

    @Test fun hanimeArtistDetailShowsOnlyMatchingWorksAndOpensTheSelectedVideo() {
        val artist = CollectionItem("Nova", "Nova", "")
        val selected = Video(Site.HANIME, "1", "Offline match", "", author = "NOVA")
        val other = selected.copy(id = "2", title = "Other work", author = "Nova Plus")
        var opened: Video? = null
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.HANIME), Shelf.FOLLOWING, { opened = it }) { item, page, _ ->
                    if (item == null) Page(items = listOf(artist))
                    else com.hanestl.flule34.account.hanimeArtistPage(item, page) { site, query, n, _ ->
                        check(site == Site.HANIME && query == artist.name && n == 1)
                        com.hanestl.flule34.network.FeedPage(listOf(other, selected), end = true)
                    }
                }
            }
        }
        awaitNode(hasText(artist.name))
        ui.onNodeWithText(artist.name).performClick()
        awaitNode(hasText(selected.title))
        ui.onNodeWithText(other.title).assertDoesNotExist()
        captureOfflineReview("hanime-artist-detail")
        ui.onNodeWithText(selected.title).performClick()
        ui.runOnIdle { check(opened == selected) }
    }

    @Test fun hanimeArtistUsesOfficialQueryAndSkipsAnUnrelatedPageBeforeStopping() {
        val artist = CollectionItem("artist:7", "Nova", "/search?query=Nova+Studio&genre=3&page=9")
        val other = Video(Site.HANIME, "1", "Not a match", "", author = "Nova Plus")
        val match = other.copy(id = "2", title = "Official match", author = "Nova Studio")
        val requests = mutableListOf<Int>()
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.HANIME), Shelf.FOLLOWING, { error("Unexpected navigation") }) { item, page, _ ->
                    if (item == null) Page(items = listOf(artist), end = true)
                    else com.hanestl.flule34.account.hanimeArtistPage(item, page) { site, query, number, filters ->
                        requests.add(number)
                        check(site == Site.HANIME && query == "Nova Studio" && filters == mapOf("genre" to "3"))
                        com.hanestl.flule34.network.FeedPage(if (number == 1) listOf(other) else listOf(match),
                            end = number == 2)
                    }
                }
            }
        }
        awaitNode(hasText(artist.name))
        ui.onNodeWithText(artist.name).performClick()
        awaitNode(hasText(match.title))
        ui.onNodeWithText(match.title).assertIsDisplayed()
        ui.onNodeWithText(other.title).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.libscope_empty_subscription)).assertDoesNotExist()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
        val language = app.resources.configuration.locales[0].language
        awaitNode(hasText(com.hanestl.flule34.feed.HanimeOptions.sort.first().label(language)))
        ui.runOnIdle { check(requests == listOf(1, 2)) { requests.toString() } }
    }

    @Test fun inactiveShelfLeavesBackToParentAndKeepsItsChild() {
        val active = androidx.compose.runtime.mutableStateOf(true)
        val artist = CollectionItem("Nova", "Nova", "")
        val sample = Video(Site.HANIME, "1", "Offline detail", "", author = artist.name)
        var parentBacks = 0
        ui.setContent {
            OfflineReviewTheme {
                androidx.activity.compose.BackHandler { parentBacks++ }
                AccountShelf(accountApi(Site.HANIME), Shelf.FOLLOWING, {}, active = active.value) { item, page, _ ->
                    when {
                        page > 1 -> Page()
                        item == null -> Page(items = listOf(artist))
                        else -> Page(videos = listOf(sample))
                    }
                }
            }
        }
        awaitNode(hasText(artist.name))
        ui.onNodeWithText(artist.name).performClick()
        awaitNode(hasText(sample.title))
        ui.runOnIdle { active.value = false }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText(sample.title).assertIsDisplayed()
        ui.runOnIdle { check(parentBacks == 1); active.value = true }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        awaitNode(hasText(artist.name))
        ui.onNodeWithText(sample.title).assertDoesNotExist()
        ui.onNodeWithContentDescription(app.getString(R.string.account_back)).assertDoesNotExist()
        ui.runOnIdle { check(parentBacks == 1) }
    }

    @Test fun artistShelfRestoresItsChildAndDirectoryQueryAfterVideo() {
        val artist = CollectionItem("Nova", "Nova", "")
        val video = Video(Site.HANIME, "1", "Offline video", "", author = artist.name)
        val requests = mutableListOf<String?>()
        val key = com.hanestl.flule34.account.ShelfKey(Site.HANIME, UUID.randomUUID().toString(), Shelf.FOLLOWING)
        ui.setContent {
            OfflineReviewTheme {
                val nav = rememberNavController()
                NavHost(nav, "library", Modifier.fillMaxSize()) {
                    composable("library") {
                        AccountShelf(accountApi(Site.HANIME), Shelf.FOLLOWING, { nav.navigate("video") }, cacheKey = key) { item, page, _ ->
                            if (page == 1) requests.add(item?.id)
                            when {
                                page > 1 -> Page()
                                item == null -> Page(items = listOf(artist))
                                item == artist -> Page(videos = listOf(video))
                                else -> error("Unexpected collection")
                            }
                        }
                    }
                    composable("video") {
                        androidx.compose.material3.TextButton(onClick = { nav.popBackStack() }) { Text("Return to shelf") }
                    }
                }
            }
        }
        awaitNode(hasText(artist.name))
        ui.onNode(hasSetTextAction()).performTextReplacement("Nov")
        ui.onNodeWithText(artist.name).performClick()
        awaitNode(hasText(video.title))
        ui.onNodeWithText(video.title).performClick()
        awaitNode(hasText("Return to shelf"))
        ui.waitForIdle()
        ui.onNodeWithText(artist.name).assertDoesNotExist()
        ui.onNodeWithText("Return to shelf").performClick()
        awaitNode(hasText(video.title))
        ui.onNodeWithContentDescription(app.getString(R.string.account_back)).performClick()
        awaitNode(hasText(artist.name))
        ui.onNode(hasSetTextAction()).assertTextContains("Nov").assertIsNotFocused()
        ui.runOnIdle { check(requests == listOf(null, artist.id)) { requests.toString() } }
    }

    @Test fun hanimeArtistDirectoryShowsOneRetryActionAndKeepsFilteredRowsOnRefreshFailure() {
        val calls = mutableListOf<Int>()
        val entries = listOf("Zeta", "Amber", "Stone").map { CollectionItem(it, it, "") }
        val refresh = kotlinx.coroutines.CompletableDeferred<Unit>()
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.HANIME), Shelf.FOLLOWING, {}) { item, page, _ ->
                    check(item == null)
                    if (page > 1) return@AccountShelf Page()
                    calls.add(page)
                    if (calls.size == 3) refresh.await()
                    if (calls.size != 2) throw java.io.IOException("Offline")
                    Page(items = entries)
                }
            }
        }
        val failure = hasText(app.getString(R.string.account_failure))
        awaitNode(failure and hasClickAction())
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.account_retry)).assertDoesNotExist()
        captureOfflineReview("hanime-artists-error")
        ui.onNode(failure and hasClickAction()).performClick()
        awaitNode(hasText("Zeta"))
        ui.onNode(hasSetTextAction()).performTextReplacement("a")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
        ui.onNodeWithText(app.getString(R.string.subs_local_name)).performClick()
        ui.onNodeWithText("Stone").assertDoesNotExist()
        val amber = ui.onNodeWithText("Amber")
        val before = amber.getUnclippedBoundsInRoot()
        val zeta = ui.onNodeWithText("Zeta").getUnclippedBoundsInRoot()
        check(before.top < zeta.top || (before.top == zeta.top && before.left < zeta.left))
        ui.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(startY = height * 0.25f, endY = height * 0.95f) }
        ui.waitUntil(5000) { calls.size == 3 }
        amber.assertIsDisplayed()
        ui.onNodeWithTag("shelf-loading").assertDoesNotExist()
        refresh.complete(Unit)
        awaitNode(failure)
        val status = ui.onNode(failure).assertIsDisplayed().getUnclippedBoundsInRoot()
        val search = ui.onNode(hasSetTextAction()).assertTextContains("a").getUnclippedBoundsInRoot()
        check(status.bottom <= search.top)
        ui.onNodeWithTag("shelf-append-error").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.account_retry)).assertIsDisplayed()
        ui.onNodeWithText("Stone").assertDoesNotExist()
        val after = amber.assertIsDisplayed().getUnclippedBoundsInRoot()
        val next = ui.onNodeWithText("Zeta").assertIsDisplayed().getUnclippedBoundsInRoot()
        check(after.left == before.left && after.right == before.right)
        check(next.top - after.top == zeta.top - before.top && next.left == zeta.left)
        ui.runOnIdle { check(calls == listOf(1, 1, 1)) }
    }

    @Test fun hanimeArtistDirectoryUsesLocalOrderAndRestoresSearchOnBack() {
        val calls = mutableListOf<Int>()
        val entries = listOf("Zulu", "Amber", "Stone").map { CollectionItem(it, it, "") }
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.HANIME), Shelf.FOLLOWING, {}) { item, page, _ ->
                    if (item == null) { calls.add(page); Page(items = entries) } else Page()
                }
            }
        }
        awaitNode(hasText("Zulu"))
        fun before(first: String, second: String) {
            val a = ui.onNodeWithText(first).getUnclippedBoundsInRoot()
            val b = ui.onNodeWithText(second).getUnclippedBoundsInRoot()
            check(a.top < b.top || (a.top == b.top && a.left < b.left))
        }
        before("Zulu", "Amber")
        ui.onNode(hasSetTextAction()).assertHeightIsEqualTo(48.dp).performTextReplacement("missing")
        awaitNode(hasText(app.getString(R.string.libscope_no_artists)))
        ui.onNodeWithContentDescription(app.getString(R.string.libscope_clear_search)).assertDoesNotExist()
        captureOfflineReview("hanime-artists-no-match")
        ui.onNode(hasSetTextAction()).performTextReplacement("  e ")
        ui.onNodeWithText("Zulu").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("  ")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
        ui.onNodeWithText(app.getString(R.string.shelf_default_order)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.subs_local_updated)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.subs_local_name)).performClick()
        ui.onNode(hasSetTextAction()).assertIsNotFocused()
        before("Amber", "Zulu")
        captureOfflineReview("hanime-artists")
        ui.onNodeWithText("Amber").performClick()
        awaitNode(hasText(app.getString(R.string.libscope_empty_subscription)))
        ui.onNodeWithContentDescription(app.getString(R.string.account_back)).performClick()
        awaitNode(hasText("Zulu"))
        ui.onNode(hasSetTextAction()).assertTextContains("  ")
        before("Amber", "Zulu")
        ui.runOnIdle { check(calls == listOf(1, 2)) { calls.toString() } }
    }

    @Test fun ruleSubscriptionsDistinguishEmptyDirectoryFromEmptySearch() {
        val empty = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent {
            OfflineReviewTheme {
                androidx.compose.runtime.key(empty.value) {
                    val noEntries = empty.value
                    AccountShelf(accountApi(Site.R34), Shelf.FOLLOWING, {}) { _, page, _ ->
                        if (noEntries || page > 1) Page()
                        else Page(items = listOf(CollectionItem("1", "Sample", "/members/1/")))
                    }
                }
            }
        }
        val noSubscriptions = hasText(app.getString(R.string.libscope_rule_no_subscriptions))
        val noMatches = hasText(app.getString(R.string.libscope_no_artists))
        awaitNode(noSubscriptions)
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        captureOfflineReview("rule-subscriptions-empty")
        ui.runOnIdle { empty.value = false }
        awaitNode(hasText("Sample"))
        val search = ui.onNode(hasSetTextAction())
        search.assertHeightIsEqualTo(48.dp)
        val clear = ui.onNodeWithContentDescription(app.getString(R.string.libscope_clear_search))
        clear.assertDoesNotExist()
        search.performTextReplacement("missing")
        awaitNode(noMatches)
        ui.onNode(noSubscriptions).assertDoesNotExist()
        search.assertHeightIsEqualTo(48.dp)
        captureOfflineReview("rule-subscriptions-no-match")
        clear.assertIsDisplayed().performClick()
        clear.assertDoesNotExist()
        ui.onNodeWithText("Sample").assertIsDisplayed()
        ui.onNode(noMatches).assertDoesNotExist()
    }

    @Test fun subscriptionBackRestoresSortedQueryAndScrollWithoutReloading() {
        val calls = mutableListOf<Int>()
        val entries = (1..60).map { CollectionItem("$it", "Offline ${100 - it}", "/members/$it/") }
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.R34), Shelf.FOLLOWING, {}) { item, page, _ ->
                    if (item == null) {
                        calls.add(page)
                        Page(items = if (page == 1) entries else emptyList())
                    } else Page()
                }
            }
        }
        awaitNode(hasText("Offline 99"))
        ui.onNode(hasSetTextAction()).performTextReplacement("Off")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
        ui.onNodeWithText(app.getString(R.string.subs_local_name)).performClick()
        awaitNode(hasText("Offline 40"))
        ui.waitUntil(5000) { calls.size >= 2 }
        ui.onNode(hasSetTextAction()).assertIsNotFocused()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(31)
        val row = ui.onNodeWithText("Offline 70")
        val top = row.assertIsDisplayed().getUnclippedBoundsInRoot().top
        row.performClick()
        awaitNode(hasText(app.getString(R.string.libscope_empty_subscription)))
        ui.onNode(hasSetTextAction()).performTextReplacement("Different")
        ui.onNodeWithContentDescription(app.getString(R.string.account_back)).performClick()
        awaitNode(hasText("Offline 70"))
        check(kotlin.math.abs((row.assertIsDisplayed().getUnclippedBoundsInRoot().top - top).value) < 1.1f)
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        ui.onNode(hasSetTextAction()).assertTextContains("Off").assertIsNotFocused()
        ui.onNodeWithText("Offline 40").assertIsDisplayed()
        ui.runOnIdle { check(calls == listOf(1, 2)) }
        captureOfflineReview("subscriptions-back")
    }

    @Test fun rulePlaylistFormFocusLimitsAndPrivateDraftStayLocal() {
        val initial = com.hanestl.flule34.account.PlaylistForm()
        var submitted: com.hanestl.flule34.account.PlaylistForm? = null
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistFormDialog(Site.R34, true, initial, {}) { submitted = it }
            }
        }
        val fields = ui.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        val save = ui.onNodeWithText(app.getString(R.string.account_save))
        fields[0].assertIsFocused().performTextReplacement("   ")
        save.assertIsNotEnabled()
        val title = "a".repeat(99) + "e\u0301"
        fields[0].performTextReplacement(title + "x")
        fields[0].assertTextContains(title)
        val description = "b".repeat(499) + "\uD834\uDD1E"
        fields[1].performTextReplacement(description + "x")
        fields[1].assertTextContains(description)
        fields[0].performTextReplacement("  Sample  ")
        fields[1].performTextReplacement("  First\nSecond  ")
        val privacy = ui.onNodeWithContentDescription(app.getString(R.string.rule_list_private))
        privacy.performScrollTo().assertIsOff().performClick().assertIsOn()
        capturePlaylistOverlay("rule-directory-editor", isDialog())
        save.assertIsEnabled().performClick()
        ui.waitUntil(5000) { submitted != null }
        ui.runOnIdle { check(submitted == initial.copy(title = "Sample", description = "First\nSecond", privateList = true)) }
    }

    @Test fun rulePlaylistEditCancelLeavesOriginalPrivateListUnchanged() {
        val original = com.hanestl.flule34.account.PlaylistForm("Sample", "Notes", true)
        var dismissed = false
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistFormDialog(Site.R34, false, original, { dismissed = true }) {
                    error("Cancel must not save")
                }
            }
        }
        ui.onAllNodes(hasSetTextAction())[0].assertTextContains(original.title)
        ui.onNodeWithContentDescription(app.getString(R.string.rule_list_private))
            .performScrollTo().assertIsOn().performClick().assertIsOff()
        ui.onNodeWithText(app.getString(R.string.feed_cancel)).performClick()
        ui.runOnIdle { check(dismissed && original.privateList) }
    }

    @Test fun hanimePlaylistEditorLimitsWholeCharactersAndPreservesDescriptionWhitespace() {
        val form = com.hanestl.flule34.account.PlaylistForm("Sample", "Original")
        var submitted: com.hanestl.flule34.account.PlaylistForm? = null
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistFormDialog(Site.HANIME, false, form, {}) { submitted = it }
            }
        }
        val fields = ui.onAllNodes(hasSetTextAction())
        fields.assertCountEquals(2)
        fields[0].assertTextContains(form.title)
        fields[1].assertTextContains(form.description)
        ui.onNode(hasText(app.getString(R.string.account_edit)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        capturePlaylistOverlay("hanime-directory-editor", isDialog())
        val save = ui.onNodeWithText(app.getString(R.string.account_save))
        fields[0].performTextReplacement("   ")
        save.assertIsNotEnabled()
        val title = "字".repeat(99) + "e\u0301"
        fields[0].performTextReplacement(title + "x")
        fields[0].assertTextContains(title)
        ui.onNodeWithText("100/100", useUnmergedTree = true).assertExists()
        val description = "a".repeat(499) + "\uD834\uDD1E"
        fields[1].performTextReplacement(description + "x")
        fields[1].assertTextContains(description)
        ui.onNodeWithText("500/500", useUnmergedTree = true).assertExists()
        fields[0].performTextReplacement("  Edited  ")
        fields[1].performTextReplacement("  First\nSecond  ")
        save.assertIsEnabled().performClick()
        ui.waitUntil(5000) { submitted != null }
        ui.runOnIdle { check(submitted == form.copy(title = "Edited", description = "  First\nSecond  ")) }
    }

    @Test fun hanimePlaylistCreationTrimsBothFields() {
        val form = com.hanestl.flule34.account.PlaylistForm("", "")
        var submitted: com.hanestl.flule34.account.PlaylistForm? = null
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistFormDialog(Site.HANIME, true, form, {}) { submitted = it }
            }
        }
        val fields = ui.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("  Created  ")
        fields[1].performTextReplacement("  First\nSecond  ")
        ui.onNodeWithText(app.getString(R.string.account_save)).assertIsEnabled().performClick()
        ui.waitUntil(5000) { submitted != null }
        ui.runOnIdle { check(submitted == form.copy(title = "Created", description = "First\nSecond")) }
    }

    @Test fun hanimePlaylistEditorPreservesLongPrefillAndCancelsWithoutSaving() {
        val form = com.hanestl.flule34.account.PlaylistForm("X".repeat(103), "Original")
        var dismissed = false
        var saved = false
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.PlaylistFormDialog(Site.HANIME, false, form, { dismissed = true }) { saved = true }
            }
        }
        val title = ui.onAllNodes(hasSetTextAction())[0]
        title.assertTextContains(form.title)
        val save = ui.onNodeWithText(app.getString(R.string.account_save))
        save.assertIsNotEnabled()
        title.performTextReplacement(form.title.dropLast(1))
        title.assertTextContains(form.title.dropLast(1))
        save.assertIsNotEnabled()
        title.performTextReplacement("Corrected")
        save.assertIsEnabled()
        ui.onNodeWithText(app.getString(R.string.feed_cancel)).performClick()
        ui.runOnIdle { check(dismissed && !saved) }
    }

    @Test fun playlistSaveNoticeSurvivesFailedReloadAndReadOnlyRetry() {
        var saves = 0
        var reads = 0
        ui.setContent {
            OfflineReviewTheme {
                val tasks = rememberTasks()
                com.hanestl.flule34.account.DirectoryNotices { notify ->
                    androidx.compose.material3.Button(onClick = {
                        saves++
                        notify(R.string.rule_directory_updated)
                        tasks.launchRead {
                            reads++
                            if (reads == 1) throw java.io.IOException("Offline")
                        }
                    }) { Text("Offline save") }
                    tasks.Status(Site.R34) { error("Retry must repeat only the failed read") }
                }
            }
        }
        ui.onNodeWithText("Offline save").performClick()
        val notice = hasText(app.getString(R.string.rule_directory_updated))
        awaitNode(notice)
        ui.onNode(notice).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.account_failure)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.account_retry)).performClick()
        ui.onNodeWithText(app.getString(R.string.account_failure)).assertDoesNotExist()
        ui.runOnIdle { check(saves == 1 && reads == 2) }
    }

    @Test fun rulePlaylistDeleteNamesWebsiteTargetAndDismissesWithoutMutation() {
        val name = "Offline 50%"
        val open = androidx.compose.runtime.mutableStateOf(true)
        var dismissals = 0
        ui.setContent {
            OfflineReviewTheme {
                if (open.value) com.hanestl.flule34.account.ConfirmRulePlaylistDelete(name, {
                    dismissals++
                    open.value = false
                }) { error("Dismissal must not confirm deletion") }
            }
        }
        val title = hasText(app.getString(R.string.rule_directory_delete_title, name))
        val message = hasText(app.getString(R.string.rule_directory_delete_message))
        awaitNode(title)
        ui.onNode(title).assertIsDisplayed()
        ui.onNode(message).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.libscope_han_directory_delete)).assertIsDisplayed().assertHasClickAction()
        capturePlaylistOverlay("rule-directory-delete", isDialog())
        ui.onNodeWithText(app.getString(R.string.feed_cancel)).performClick()
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.runOnIdle { check(dismissals == 1); open.value = true }
        awaitNode(title)
        pressDialogBack(isDialog())
        ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle { check(dismissals == 2) }
    }

    @Test fun rulePlaylistDirectorySearchSortAndBackUseAllPages() {
        val reads = mutableListOf<Int>()
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.R34), Shelf.PLAYLISTS, {}) { item, page, _ ->
                    if (item != null) Page() else {
                        reads.add(page)
                        when (page) {
                            1 -> Page(items = listOf(CollectionItem("1", "Zulu sample", "", videoCount = 0)))
                            2 -> Page(items = listOf(CollectionItem("2", "Amber sample", "", videoCount = 12)))
                            else -> Page()
                        }
                    }
                }
            }
        }
        awaitNode(hasText("Amber sample"))
        val search = ui.onNode(hasSetTextAction())
        val amber = ui.onNodeWithText("Amber sample")
        val zulu = ui.onNodeWithText("Zulu sample")
        check(zulu.getUnclippedBoundsInRoot().top < amber.getUnclippedBoundsInRoot().top)
        search.assertHeightIsEqualTo(48.dp).performTextReplacement("missing")
        ui.onNodeWithText(app.getString(R.string.rule_directory_no_match)).assertIsDisplayed()
        ui.onNodeWithContentDescription(app.getString(R.string.libscope_clear_search)).performClick()
        search.performTextReplacement(" SaMpLe ")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
        ui.onNodeWithText(app.getString(R.string.rule_directory_count)).performClick()
        search.assertIsNotFocused()
        check(amber.getUnclippedBoundsInRoot().top < zulu.getUnclippedBoundsInRoot().top)
        captureOfflineReview("rule-playlist-directory")
        amber.performClick()
        awaitNode(hasText(app.getString(R.string.libscope_empty_rule_playlist)))
        ui.onNodeWithContentDescription(app.getString(R.string.account_back)).performClick()
        awaitNode(hasText("Amber sample"))
        search.assertTextContains(" SaMpLe ").assertIsNotFocused()
        check(amber.getUnclippedBoundsInRoot().top < zulu.getUnclippedBoundsInRoot().top)
        ui.runOnIdle { check(reads == listOf(1, 2, 3)) }
    }

    @Test fun preloadedDirectoryShowsRetryAndKeepsHeadUntilComplete() {
        val key = com.hanestl.flule34.account.ShelfKey(Site.HANIME, "partial-directory", Shelf.PLAYLISTS)
        val cache = com.hanestl.flule34.account.libraryCache
        fun row(id: String) = Page(items = listOf(CollectionItem(id, "Entry $id", "/lists/$id/")))
        kotlinx.coroutines.runBlocking { cache.preload(key) { row("head") } }
        var offline = true
        try {
            ui.setContent {
                OfflineReviewTheme {
                    AccountShelf(accountApi(Site.HANIME), Shelf.PLAYLISTS, {}, cacheKey = key) { _, page, _ ->
                        if (offline) throw java.io.IOException("Offline")
                        when (page) {
                            1 -> row("first")
                            2 -> row("second")
                            else -> Page()
                        }
                    }
                }
            }
            val retry = app.getString(R.string.account_retry)
            awaitNode(hasText(retry))
            ui.onNodeWithText("Entry head").assertIsDisplayed()
            ui.runOnIdle { offline = false }
            ui.onNodeWithText(retry).performClick()
            awaitNode(hasText("Entry second"))
            ui.onNodeWithText("Entry first").assertIsDisplayed()
            ui.onNodeWithText("Entry head").assertDoesNotExist()
            ui.onNodeWithText(retry).assertDoesNotExist()
        } finally {
            cache.invalidate(Site.HANIME, Shelf.PLAYLISTS)
        }
    }

    @Test fun hanimePlaylistDirectoryRetriesFromFirstPageWithoutShowingPartialRows() {
        val calls = mutableListOf<Int>()
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.HANIME), Shelf.PLAYLISTS, {}) { item, page, _ ->
                    check(item == null)
                    calls.add(page)
                    if (calls.size == 2) throw java.io.IOException("Offline")
                    val title = if (calls.size == 1) "Partial row" else "Complete $page"
                    if (page > 2) Page() else Page(items = listOf(CollectionItem("$page", title, "/lists/$page/")))
                }
            }
        }
        val message = app.getString(R.string.libscope_han_directory_error, app.getString(R.string.account_failure))
        awaitNode(hasText(message))
        ui.onNodeWithText(message).assertIsDisplayed()
        ui.onNodeWithText("Partial row").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.libscope_han_directory_empty)).assertDoesNotExist()
        captureOfflineReview("hanime-directory-error")
        ui.onNodeWithText(app.getString(R.string.account_retry)).assertIsDisplayed().performClick()
        awaitNode(hasText("Complete 2"))
        ui.onNodeWithText("Complete 1").assertIsDisplayed()
        ui.onNodeWithText("Partial row").assertDoesNotExist()
        ui.onNodeWithText(message).assertDoesNotExist()
        ui.runOnIdle { check(calls == listOf(1, 2, 1, 2, 3)) }
    }

    @Test fun playlistSystemBackKeepsLoadedSecondPageAndPosition() {
        val calls = mutableListOf<Int>()
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.HANIME), Shelf.PLAYLISTS, {}) { item, page, _ ->
                    if (item == null) {
                        calls.add(page)
                        if (page > 2) Page() else Page(items = (1..24).map {
                            CollectionItem("$page-$it", "List $page-$it", "/lists/$page-$it/", videoCount = it)
                        })
                    } else Page()
                }
            }
        }
        awaitNode(hasText("List 1-1"))
        val list = ui.onNode(hasScrollToIndexAction())
        for (count in 1..2) {
            val label = app.resources.getQuantityString(R.plurals.libscope_han_directory_count, count, count)
            ui.onNodeWithText(label).assertIsDisplayed()
        }
        ui.onAllNodesWithContentDescription(app.getString(R.string.libscope_han_directory_actions))[0].performClick()
        val menu = hasAnyAncestor(isPopup())
        ui.onNode(hasText(app.getString(R.string.libscope_han_directory_edit)) and menu).assertIsDisplayed()
        ui.onNode(hasText(app.getString(R.string.libscope_han_directory_delete)) and menu).assertIsDisplayed()
        capturePlaylistOverlay("hanime-directory-menu", isPopup())
        pressPopupBack()
        ui.waitUntil(5000) { ui.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
        ui.onAllNodesWithContentDescription(app.getString(R.string.libscope_han_directory_actions))[0].performClick()
        ui.onNodeWithText(app.getString(R.string.libscope_han_directory_delete)).performClick()
        val prompt = app.getString(R.string.libscope_han_directory_delete_title)
        awaitNode(hasText(prompt))
        val message = app.getString(R.string.libscope_han_directory_delete_message, "List 1-1")
        ui.onNode(hasText(message) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        capturePlaylistOverlay("hanime-directory-delete", isDialog())
        ui.onNodeWithText(app.getString(R.string.feed_cancel)).performClick()
        ui.onNodeWithText(prompt).assertDoesNotExist()
        ui.onNodeWithText("List 1-1").assertIsDisplayed()
        ui.runOnIdle { check(calls == listOf(1, 2, 3)) }
        list.performScrollToIndex(35)
        val row = ui.onNodeWithText("List 2-12")
        val top = row.assertIsDisplayed().getUnclippedBoundsInRoot().top
        row.performClick()
        awaitNode(hasText(app.getString(R.string.libscope_empty_han_playlist)))
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        awaitNode(hasText("List 2-12"))
        check(kotlin.math.abs((row.assertIsDisplayed().getUnclippedBoundsInRoot().top - top).value) < 1.1f)
        ui.runOnIdle { check(calls == listOf(1, 2, 3)) }
        captureOfflineReview("playlists-back")
    }

    @Test fun subscriptionsSearchAllPagesAndSortByNameOrLatestVideo() {
        val first = CollectionItem("1", "Beta", "/members/1/")
        val second = CollectionItem("2", "Alpha", "/members/2/")
        val calls = mutableListOf<String>()
        ui.setContent {
            MaterialTheme {
                Column {
                    val tasks = rememberTasks()
                    val pages = rememberShelfPages(tasks) { number ->
                        when (number) {
                            1 -> Page(items = listOf(first))
                            2 -> Page(items = listOf(second))
                            else -> Page()
                        }
                    }
                    SubscriptionBrowser(pages, tasks, 1, {}, {}) { item ->
                        calls += item.id
                        val label = if (item == first) "2 hours ago" else "yesterday"
                        listOf(Video(Site.R34, item.id, item.name, "", publishedLabel = label))
                    }
                }
            }
        }
        awaitNode(hasText(first.name))
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput(" aLP ")
        awaitNode(hasText(second.name))
        ui.onNodeWithText(first.name).assertDoesNotExist()
        search.performTextClearance()
        fun sort(label: Int) {
            ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
            ui.onNodeWithText(app.getString(label)).performClick()
        }
        fun top(item: CollectionItem) = ui.onNodeWithText(item.name).fetchSemanticsNode().boundsInRoot.top
        sort(R.string.subs_local_name)
        ui.waitForIdle()
        check(top(second) < top(first) && calls.isEmpty())
        sort(R.string.subs_local_updated)
        ui.waitForIdle()
        check(top(first) < top(second))
        sort(R.string.subscription_added)
        sort(R.string.subs_local_updated)
        ui.runOnIdle { check(calls.sorted() == listOf("1", "2")) }
    }

    @Test fun subscriptionUpdatedOrderSurvivesDetailWithoutReadingFreshSourcesAgain() {
        val entries = listOf(CollectionItem("1", "Older", "/members/1/"),
            CollectionItem("2", "Newer", "/members/2/"))
        val requests = mutableListOf<String>()
        val detail = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme {
                val tasks = rememberTasks()
                val pages = rememberShelfPages(tasks) { page ->
                    if (page == 1) Page(items = entries) else Page()
                }
                val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                if (detail.value) Text("Offline detail")
                else holder.SaveableStateProvider("directory") {
                    SubscriptionBrowser(pages, tasks, 1, { detail.value = true }, {}) { item ->
                        requests.add(item.id)
                        val age = if (item == entries.first()) "yesterday" else "2 hours ago"
                        listOf(Video(Site.R34, item.id, item.name, "", publishedLabel = age))
                    }
                }
            }
        }
        val newer = ui.onNodeWithText("Newer")
        val older = ui.onNodeWithText("Older")
        fun newestFirst() = newer.getUnclippedBoundsInRoot().top < older.getUnclippedBoundsInRoot().top
        awaitNode(hasText("Older"))
        check(!newestFirst())
        ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
        ui.onNodeWithText(app.getString(R.string.subs_local_updated)).performClick()
        ui.waitUntil(10_000) { newestFirst() }
        newer.performClick()
        ui.onNodeWithText("Offline detail").assertIsDisplayed()
        ui.runOnIdle { detail.value = false }
        awaitNode(hasText("Newer"))
        check(newestFirst())
        ui.runOnIdle { check(requests.sorted() == listOf("1", "2")) }
    }

    @Test fun subscriptionUpdatesShowBatchProgressAndRetryOnlyMissingSources() {
        val entries = (1..5).map { CollectionItem("$it", "Source $it", "/members/$it/") }
        val firstBatch = kotlinx.coroutines.CompletableDeferred<Unit>()
        val lastSource = kotlinx.coroutines.CompletableDeferred<Unit>()
        val retry = kotlinx.coroutines.CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                val tasks = rememberTasks()
                val pages = rememberShelfPages(tasks) { page ->
                    if (page == 1) Page(items = entries) else Page()
                }
                SubscriptionBrowser(pages, tasks, 1, {}, {}) { item ->
                    requests.add(item.id)
                    if (item != entries.last()) firstBatch.await()
                    else if (requests.count { it == item.id } == 1) {
                        lastSource.await()
                        throw java.io.IOException("Offline")
                    } else retry.await()
                    listOf(Video(Site.R34, item.id, item.name, "", publishedLabel = "1 hour ago"))
                }
            }
        }
        fun progress(n: Int) = hasText(app.getString(R.string.libscope_rule_updates_progress, n, entries.size))
        val partial = hasText(app.getString(R.string.subscription_partial))
        awaitNode(hasText("Source 1"))
        ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
        ui.onNodeWithText(app.getString(R.string.subs_local_updated)).performClick()
        awaitNode(progress(0))
        firstBatch.complete(Unit)
        awaitNode(progress(4))
        ui.onNode(progress(4)).assertIsDisplayed()
        captureOfflineReview("rule-subscriptions-progress")
        lastSource.complete(Unit)
        awaitNode(partial)
        ui.onNode(progress(4)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.account_retry)).performClick()
        awaitNode(progress(4))
        ui.onNode(partial).assertDoesNotExist()
        retry.complete(Unit)
        ui.waitUntil(5000) { ui.onAllNodes(progress(4)).fetchSemanticsNodes().isEmpty() }
        ui.onNode(partial).assertDoesNotExist()
        ui.onNode(progress(5)).assertDoesNotExist()
        ui.runOnIdle { check(requests.sorted() == listOf("1", "2", "3", "4", "5", "5")) }
    }

    @Test fun subscriptionSortRestoresWithoutFetching() {
        check(app.packageName.endsWith(".nativedebug"))
        val phase = InstrumentationRegistry.getArguments().getString("haruCachePhase", "local")
        require(phase in listOf("seed", "restore", "local"))
        val name = if (phase == "local") "test_sort_local" else "test_sort_seed"
        val prefs = app.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
        fun report(message: String) {
            InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                putString("stream", "$message\n")
            })
        }
        val process = android.os.Process.myPid()
        val older = CollectionItem("1", "Older", "/members/1/")
        val newer = CollectionItem("2", "Newer", "/members/2/")
        val cache = SubscriptionActivityCache(prefs) { "offline" }
        if (phase != "restore") {
            val now = System.currentTimeMillis() / 1000
            cache.invalidate()
            runBlocking {
                cache.open()!!.write(mapOf(older.id to SubscriptionStamp(now, now - 7200),
                    newer.id to SubscriptionStamp(now, now - 3600)))
            }
            check(prefs.edit().putInt("writer", process).commit())
            if (phase == "seed") {
                report("Cache seed: writer=$process")
                return
            }
        }
        try {
            val writer = prefs.getInt("writer", -1)
            check(writer > 0 && (phase == "local" || writer != process))
            var requests = 0
            ui.setContent {
                MaterialTheme {
                    Column {
                        val tasks = rememberTasks()
                        val pages = rememberShelfPages(tasks) { number ->
                            if (number == 1) Page(items = listOf(older, newer)) else Page()
                        }
                        SubscriptionBrowser(pages, tasks, 1, {}, {}, cache) { requests++; emptyList() }
                    }
                }
            }
            awaitNode(hasText(newer.name))
            fun top(item: CollectionItem) = ui.onNodeWithText(item.name).fetchSemanticsNode().boundsInRoot.top
            check(top(older) < top(newer))
            ui.onNodeWithContentDescription(app.getString(R.string.feed_sort)).performClick()
            ui.onNodeWithText(app.getString(R.string.subs_local_updated)).performClick()
            ui.waitUntil(10_000) { top(newer) < top(older) }
            ui.runOnIdle { check(requests == 0) }
            if (phase == "restore") report("Cache restore: writer=$writer reader=$process requests=$requests")
        } finally { prefs.edit().clear().commit() }
    }

    @Test fun subscriptionSearchLoadsBeyondFivePagesWithoutManualContinuation() {
        val calls = mutableListOf<Int>()
        ui.setContent {
            MaterialTheme {
                Column {
                    ShelfContents(accountApi(Site.R34), Shelf.FOLLOWING, null, {}, {}) { number, _ ->
                        calls += number
                        if (number > 7) Page() else
                            Page(items = listOf(CollectionItem("$number", "Author $number", "/members/$number/")))
                    }
                }
            }
        }
        awaitNode(hasText("Author 1"))
        ui.onNode(hasSetTextAction()).performTextInput("Author 7")
        awaitNode(hasText("Author 7"))
        ui.waitUntil(10000) { calls.size >= 8 }
        ui.runOnIdle { check(calls == (1..8).toList()) { calls.toString() } }
    }

    private fun unsubscribe(name: String) = hasContentDescription(app.getString(R.string.account_unfollow) + "，" + name)

    @Test fun hanimeUnsubscribeCancelsKeepsFailedRowsAndOnlyRemovesTheConfirmedArtist() {
        val first = CollectionItem("artist:1", "Nova 100%", "")
        val second = CollectionItem("artist:2", "Nova Plus", "")
        val requests = mutableListOf<CollectionItem>()
        ui.setContent {
            OfflineReviewTheme {
                AccountShelf(accountApi(Site.HANIME), Shelf.FOLLOWING, { error("Unexpected video") },
                    unfollow = { item ->
                        requests.add(item)
                        if (requests.size == 1) throw java.io.IOException("Offline")
                    }) { item, page, _ ->
                    check(item == null && page == 1)
                    Page(items = listOf(first, second), end = true)
                }
            }
        }
        fun prompt(item: CollectionItem) {
            val bell = unsubscribe(item.name) and isEnabled()
            awaitNode(bell)
            ui.onNodeWithText(app.getString(R.string.account_unfollow)).assertDoesNotExist()
            ui.onNode(bell).assertIsDisplayed().assertHasClickAction().performClick()
            val message = app.getString(R.string.libscope_rule_unsubscribe_prompt, item.name)
            awaitNode(hasText(message) and hasAnyAncestor(isDialog()))
            ui.onNodeWithText(message).assertIsDisplayed()
        }
        fun dismiss(action: Int) {
            ui.onNode(hasText(app.getString(action)) and hasAnyAncestor(isDialog())).performClick()
            ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        }
        prompt(first)
        dismiss(R.string.feed_cancel)
        ui.runOnIdle { check(requests.isEmpty()) }
        prompt(second)
        dismiss(R.string.libscope_rule_confirm)
        awaitNode(hasText(app.getString(R.string.account_failure)))
        ui.onNodeWithText(first.name).assertIsDisplayed()
        ui.onNodeWithText(second.name).assertIsDisplayed()
        ui.runOnIdle { check(requests == listOf(second)) }
        prompt(second)
        dismiss(R.string.libscope_rule_confirm)
        ui.waitUntil(5000) { ui.onAllNodesWithText(second.name).fetchSemanticsNodes().isEmpty() }
        awaitNode(unsubscribe(first.name) and isEnabled())
        ui.onNodeWithText(first.name).assertIsDisplayed()
        ui.onNode(unsubscribe(second.name)).assertDoesNotExist()
        ui.runOnIdle { check(requests == listOf(second, second)) }
    }

    @Test fun ruleUnsubscribeNamesTheSelectionAndRequiresExplicitConfirmation() {
        val selection = androidx.compose.runtime.mutableStateOf<CollectionItem?>(null)
        val entries = listOf(CollectionItem("one", "Sample 100%", "/members/1/"),
            CollectionItem("two", "Second", "/models/second/"))
        val confirmed = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                SubscriptionGrid(entries, 1, true, { error("Unexpected navigation") }, { selection.value = it }) {}
                selection.value?.let { selected ->
                    com.hanestl.flule34.account.ConfirmRuleUnsubscribe(selected.name, { selection.value = null }) {
                        confirmed.add(selected.id)
                        selection.value = null
                    }
                }
            }
        }
        fun prompt(index: Int) {
            val card = hasText(entries[index].name) and hasClickAction()
            ui.onNodeWithText(app.getString(R.string.account_unfollow)).assertDoesNotExist()
            ui.onNode(unsubscribe(entries[index].name) and hasAnyAncestor(card))
                .assertIsDisplayed().assertHasClickAction().performClick()
            val prompt = app.getString(R.string.libscope_rule_unsubscribe_prompt, entries[index].name)
            awaitNode(hasText(prompt) and hasAnyAncestor(isDialog()))
            ui.waitUntil(5000) { ui.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
            ui.onNodeWithText(prompt).assertIsDisplayed()
        }
        fun awaitClosed() = ui.waitUntil(5000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        prompt(0)
        capturePlaylistOverlay("rule-unsubscribe-confirm", isDialog())
        ui.onNodeWithText(app.getString(R.string.feed_cancel)).performClick()
        awaitClosed()
        prompt(1)
        pressDialogBack(isDialog())
        awaitClosed()
        ui.runOnIdle { check(confirmed.isEmpty()) }
        prompt(1)
        ui.onNode(hasText(app.getString(R.string.libscope_rule_confirm)) and hasAnyAncestor(isDialog())).performClick()
        awaitClosed()
        ui.runOnIdle { check(confirmed == listOf("two")) }
    }

    @Test fun subscriptionsSwitchColumnsAndKeepSeparateActions() {
        val columns = mutableIntStateOf(2)
        val entries = listOf(CollectionItem("a", "Alpha", "/members/1/"), CollectionItem("b", "Beta", "/channels/2/"))
        var opened: CollectionItem? = null
        var removed: CollectionItem? = null
        ui.setContent {
            MaterialTheme {
                SubscriptionGrid(entries, columns.intValue, true, { opened = it }, { removed = it }) { Text("More") }
            }
        }
        awaitNode(hasText("Beta"))
        fun bounds(name: String) = ui.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        check(bounds("Alpha").right <= bounds("Beta").left)
        check(bounds("More").top >= bounds("Beta").bottom)
        ui.onNodeWithText(app.getString(R.string.translate_user)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.feed_channel)).assertIsDisplayed()
        val bell = ui.onNode(unsubscribe("Alpha")).assertIsDisplayed().assertHasClickAction()
        ui.onNode(unsubscribe("Beta")).assertDoesNotExist()
        ui.onNodeWithContentDescription(app.getString(R.string.libscope_more_actions)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.account_unfollow)).assertDoesNotExist()
        captureOfflineReview("rule-subscriptions-double")
        ui.onNodeWithText("Beta").performClick()
        ui.runOnIdle { check(opened == entries[1] && removed == null) }
        bell.performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.runOnIdle {
            check(opened == entries[1] && removed == entries[0])
            columns.intValue = 1
        }
        check(bounds("Alpha").bottom <= bounds("Beta").top)
        ui.waitUntil(5000) { ui.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
        captureOfflineReview("rule-subscriptions-single")
    }

    @Test fun cachedRuleProfileKeepsManualRetryAndVerificationVisible() {
        val background = androidx.compose.runtime.mutableStateOf(true)
        lateinit var tasks: com.hanestl.flule34.account.Tasks
        ui.setContent {
            OfflineReviewTheme {
                tasks = rememberTasks()
                Column {
                    Text("Cached member")
                    ProfileLoadStatus(Site.R34, tasks, reading = true, background = background.value) {}
                }
            }
        }
        val retry = hasText(app.getString(R.string.hub_profile_retry))
        ui.runOnIdle { tasks.error = R.string.account_failure }
        ui.onNodeWithText("Cached member").assertIsDisplayed()
        ui.onNode(retry).assertDoesNotExist()
        ui.runOnIdle { tasks.error = R.string.account_verify }
        ui.onNode(hasClickAction() and hasText(app.getString(R.string.account_verify))).assertIsDisplayed()
        ui.runOnIdle { background.value = false; tasks.error = R.string.account_failure }
        ui.onNode(retry).assertIsDisplayed()
    }

    @Test fun profileRetryRepeatsOnlyTheReadAndKeepsVerificationAvailable() {
        var attempts = 0
        lateinit var tasks: com.hanestl.flule34.account.Tasks
        ui.setContent {
            MaterialTheme {
                tasks = rememberTasks()
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    tasks.launchRead { if (++attempts == 1) error("offline") }
                }
                ProfileLoadStatus(Site.R34, tasks, true) { error("Expected original read") }
            }
        }
        val retry = hasText(app.getString(R.string.hub_profile_retry))
        awaitNode(retry)
        ui.onNode(retry).assertIsDisplayed().performClick()
        ui.waitUntil(5000) { attempts == 2 && !tasks.busy }
        ui.onNode(retry).assertDoesNotExist()
        ui.runOnIdle { tasks.error = R.string.account_verify }
        ui.onNode(retry).assertDoesNotExist()
        ui.onNode(hasClickAction() and hasText(app.getString(R.string.account_verify))).assertIsDisplayed()
    }

    @Test fun missingProfileKeepsSiteMessageUntilExplicitBack() {
        val selected = androidx.compose.runtime.mutableStateOf(Site.R34)
        var returns = 0
        ui.setContent {
            OfflineReviewTheme {
                val site = selected.value
                Section(site.accountTitle, { returns++ }) {
                    ProfileDetails(site, ProfileSlot(null)) { error("Unexpected automatic navigation") }
                }
            }
        }
        for (site in Site.entries) {
            ui.runOnIdle { selected.value = site }
            val hanime = site == Site.HANIME
            val title = if (hanime) R.string.hub_hanime_inactive else R.string.hub_r34_inactive
            val hint = if (hanime) R.string.hub_hanime_inactive_hint else R.string.hub_r34_inactive_hint
            val header = if (hanime) R.string.hub_hanime_account else R.string.hub_r34_account
            ui.onNode(hasText(app.getString(header)) and hasAnyAncestor(hasTestTag("section-header"))).assertIsDisplayed()
            ui.onNodeWithText(app.getString(title)).assertIsDisplayed()
            ui.onNodeWithText(app.getString(hint)).assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.account_logout)).assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.hub_public_page)).assertDoesNotExist()
            captureOfflineReview("profile-inactive-${site.name.lowercase()}")
            ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
            ui.runOnIdle { check(returns == site.ordinal + 1) }
        }
    }

    @Test fun profileLogoutPromptNamesOnlyTheSelectedSiteAndCancelDoesNothing() {
        val selected = androidx.compose.runtime.mutableStateOf<Site?>(Site.R34)
        ui.setContent {
            MaterialTheme {
                selected.value?.let { site ->
                    ProfileLogoutDialog(site, { selected.value = null }) { error("Unexpected confirmation") }
                }
            }
        }
        for (site in listOf(Site.R34, Site.HANIME)) {
            ui.runOnIdle { selected.value = site }
            val title = hasText(app.getString(R.string.hub_logout_title, site.fullName))
            awaitNode(title)
            ui.onNode(title).assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.local_logout_hint, site.fullName)).assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.hub_logout_action)).assertHasClickAction()
            ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
            ui.runOnIdle { check(selected.value == null) }
            ui.onNode(title).assertDoesNotExist()
        }
    }

    @Test fun siteAvatarFallbackKeepsLibrarySizesForEmptyAndInvalidImages() {
        val image = androidx.compose.runtime.mutableStateOf<String?>(null)
        val sizes = listOf(38, 44, 48)
        ui.setContent {
            OfflineReviewTheme {
                Column {
                    sizes.forEachIndexed { index, size ->
                        SiteAvatar(if (index == 0) Site.R34 else Site.HANIME, image.value, size,
                            androidx.compose.material.icons.Icons.Outlined.PersonOutline)
                    }
                }
            }
        }
        val avatars = ui.onAllNodesWithTag("site-avatar-fallback", useUnmergedTree = true)
        fun checkSizes() {
            avatars.assertCountEquals(sizes.size)
            sizes.forEachIndexed { index, size ->
                avatars[index].assertIsDisplayed().assertWidthIsEqualTo(size.dp).assertHeightIsEqualTo(size.dp)
            }
        }
        checkSizes()
        ui.runOnIdle { image.value = "  " }
        checkSizes()
        ui.runOnIdle { image.value = "data:image/png;base64,AA==" }
        ui.waitUntil(5000) { avatars.fetchSemanticsNodes().size == sizes.size }
        checkSizes()
    }

    @Test fun siteAvatarRequestsUseOnlyTheMatchingSiteOrigin() {
        fun origin(site: Site, address: String) = siteAvatarRequest(app, site, address).httpHeaders["Referer"]
        for (site in Site.entries) {
            check(origin(site, "  ${site.base}/avatar.png  ") == site.base + "/")
            check(origin(site, "${site.base}.invalid/avatar.png") == null)
            check(origin(site, "https://example.invalid/avatar.png") == null)
        }
        val cdn = "https://vdownload.hembed.com/avatar.png"
        check(origin(Site.HANIME, cdn) == Site.HANIME.base + "/")
        check(origin(Site.R34, cdn) == null)
        check(origin(Site.HANIME, "http://vdownload.hembed.com/avatar.png") == null)
        check(origin(Site.R34, "https://images.rule34video.com/avatar.png") == Site.R34.base + "/")
    }

    @Test fun narrowAccountCardsWrapNamesAndIgnoreMismatchedProfiles() {
        val name = "North Studio Sample Member Extended Display Name"
        val identity = androidx.compose.runtime.mutableStateOf<String?>("42")
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        val profile = com.hanestl.flule34.account.Profile("42", name)
        var clicks = 0
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(0.8f)) {
                        AccountSummary(site.value, identity.value, profile) { clicks++ }
                    }
                }
            }
        }
        for (target in Site.entries) {
            ui.runOnIdle { site.value = target; identity.value = "42" }
            val title = ui.onNodeWithText(name, useUnmergedTree = true)
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            title.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
            check(!layouts.single().hasVisualOverflow)
            val subtitle = ui.onNodeWithText(app.getString(R.string.hub_user_id, "42"), useUnmergedTree = true)
            check(subtitle.getUnclippedBoundsInRoot().top >= title.getUnclippedBoundsInRoot().bottom)
            ui.onNodeWithTag("profile-${target.name}").performClick()
            ui.runOnIdle { identity.value = "99" }
            ui.onNodeWithText(name).assertDoesNotExist()
            ui.onNodeWithText(app.getString(target.accountTitle)).assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.hub_user_id, "99")).assertIsDisplayed()
            ui.runOnIdle { identity.value = null }
            ui.onNodeWithText(app.getString(R.string.hub_signed_out)).assertIsDisplayed()
            ui.onNodeWithText(name).assertDoesNotExist()
        }
        ui.runOnIdle { check(clicks == Site.entries.size) }
    }

    @Test fun accountSummariesRetainKnownNamesAndResetOnlyTheChangedSite() {
        checkIsolatedPackage()
        val reads = mutableListOf<Site>()
        val destinations = mutableListOf<String>()
        val owner = androidx.compose.runtime.mutableStateOf("42")
        lateinit var slots: Map<Site, ProfileSlot>
        ui.setContent {
            OfflineReviewTheme {
                val values = mapOf("account_R34_id" to owner.value, "account_HANIME_id" to "42")
                slots = rememberProfileSlots(values)
                ProfileHub(values, slots, loadProfile = { api ->
                    reads.add(api.site)
                    null
                }) { destinations.add(it) }
            }
        }
        val first = ui.runOnIdle { slots.getValue(Site.R34) }
        ui.runOnIdle {
            first.update(com.hanestl.flule34.account.Profile("42", "42"))
            slots.getValue(Site.HANIME).update(com.hanestl.flule34.account.Profile("42", "Demo H"))
        }
        ui.onNodeWithText(app.getString(R.string.hub_r34_account)).assertIsDisplayed()
        ui.onNodeWithText("42").assertDoesNotExist()
        ui.runOnIdle {
            first.update(com.hanestl.flule34.account.Profile("42", "Demo R"))
            first.update(com.hanestl.flule34.account.Profile("42", "42"))
            first.update(com.hanestl.flule34.account.Profile("73", "Wrong account"))
            val hanime = slots.getValue(Site.HANIME)
            hanime.update(com.hanestl.flule34.account.Profile("42", "42", subscriberCount = 0L))
            check(hanime.member?.subscriberCount == 0L && first.member?.subscriberCount == null)
        }
        ui.onNodeWithText("Demo R").assertIsDisplayed()
        ui.onNodeWithText("Demo H").assertIsDisplayed()
        captureOfflineReview("profile-signed-in")
        ui.onNodeWithTag("profile-R34").performScrollTo().performClick()
        ui.onNodeWithTag("profile-HANIME").performScrollTo().performClick()
        ui.runOnIdle {
            check(destinations == listOf("account/R34", "account/HANIME"))
            check(reads.count { it == Site.R34 } == 1 && reads.count { it == Site.HANIME } == 1)
        }
        ui.runOnIdle { owner.value = "73" }
        ui.onNodeWithText("Demo R").assertDoesNotExist()
        ui.runOnIdle { first.update(com.hanestl.flule34.account.Profile("42", "Late response")) }
        ui.onNodeWithText("Late response").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.hub_user_id, "73")).assertIsDisplayed()
        ui.runOnIdle { owner.value = "" }
        ui.onNodeWithText(app.getString(R.string.hub_signed_out)).assertIsDisplayed()
        ui.onNodeWithText("Demo H").assertIsDisplayed()
        captureOfflineReview("profile-mixed")
        ui.onNodeWithTag("profile-HANIME").performScrollTo().performClick()
        ui.runOnIdle {
            check(destinations == listOf("account/R34", "account/HANIME", "account/HANIME"))
            check(reads.count { it == Site.R34 } == 2 && reads.count { it == Site.HANIME } == 1)
        }
        ui.onNodeWithTag("profile-R34").performScrollTo().performClick()
        awaitNode(hasTestTag("signin-R34"))
        ui.onNodeWithTag("signin-HANIME").assertDoesNotExist()
        pressDialogBack(hasTestTag("signin-R34"))
        ui.waitUntil(5000) { ui.onAllNodes(hasTestTag("signin-R34")).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Demo H").assertIsDisplayed()
        ui.runOnIdle { check(destinations.size == 3) }
    }

    @Test fun hanimePasswordOpensThreeMaskedFieldsAndCancelDoesNotSubmit() {
        val visible = androidx.compose.runtime.mutableStateOf(false)
        var submissions = 0
        ui.setContent {
            MaterialTheme {
                ProfileDetailBody(Site.HANIME, "73", null, false, false, onRefresh = {},
                    open = { error("Unexpected website") }, onLogout = {}, onPassword = { visible.value = true }) {}
                if (visible.value) HanimePasswordDialog(submit = { _, _ -> submissions++ },
                    dismiss = { visible.value = false }, updated = { error("Unexpected change") })
            }
        }
        ui.onNodeWithText(app.getString(R.string.hub_password)).performScrollTo().performClick()
        awaitNode(hasSetTextAction())
        ui.onAllNodes(hasSetTextAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)).assertCountEquals(3)
        ui.onNodeWithText(app.getString(R.string.hub_password_apply)).assertIsNotEnabled()
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        ui.runOnIdle { check(submissions == 0 && !visible.value) }
    }

    @Test fun hanimeAvatarActionIsIndependentAndDisabledDuringUpload() {
        val busy = androidx.compose.runtime.mutableStateOf(false)
        val site = androidx.compose.runtime.mutableStateOf(Site.HANIME)
        var selections = 0
        ui.setContent {
            MaterialTheme {
                ProfileDetailBody(site.value, "73", null, false, busy.value, onRefresh = {},
                    open = { error("Unexpected navigation") }, onLogout = {}, onEdit = { error("Unexpected edit") },
                    onAvatar = { selections++ }) {}
            }
        }
        val action = ui.onNodeWithText(app.getString(R.string.hub_avatar_change))
        action.performScrollTo().assertIsEnabled().performClick()
        ui.runOnIdle { check(selections == 1); busy.value = true }
        action.assertIsNotEnabled()
        ui.runOnIdle { site.value = Site.R34 }
        action.assertDoesNotExist()
    }

    @Test fun hanimeProfileEditorRetainsDraftAfterFailureAndWaitsForSave() {
        val visible = androidx.compose.runtime.mutableStateOf(true)
        var writes = 0
        var completed = false
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        ui.setContent {
            MaterialTheme {
                Text("Offline")
                if (visible.value) HanimeProfileEditor(
                    load = { com.hanestl.flule34.account.ProfileEdit("Demo", "demo@example.invalid") },
                    save = {
                        check(it.name == "North" && it.email == "demo@example.invalid")
                        if (++writes == 1) error("offline")
                        gate.await()
                    }, dismiss = { visible.value = false }, saved = { completed = true; visible.value = false })
            }
        }
        awaitNode(hasText("Demo") and hasSetTextAction())
        val save = ui.onNodeWithText(app.getString(R.string.account_save))
        val name = ui.onAllNodes(hasSetTextAction())[0]
        name.performTextReplacement(" ")
        save.assertIsNotEnabled()
        name.performTextReplacement("North")
        save.performClick()
        awaitNode(hasText(app.getString(R.string.account_failure)))
        ui.onNodeWithText("North").assertIsDisplayed()
        save.performClick()
        save.assertIsNotEnabled()
        ui.runOnIdle { check(writes == 2 && !completed) }
        gate.complete(Unit)
        ui.waitUntil(5000) { !visible.value }
        ui.runOnIdle { check(completed && writes == 2) }
    }

    @Test fun hanimeEditorCancelDoesNotWriteOrOpenWebsite() {
        val editing = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            MaterialTheme {
                ProfileDetailBody(Site.HANIME, "73", null, false, false, onRefresh = {},
                    open = { error("Unexpected navigation") }, onLogout = {}, onEdit = { editing.value = true }) {}
                if (editing.value) HanimeProfileEditor(
                    load = { com.hanestl.flule34.account.ProfileEdit("Demo", "demo@example.invalid") },
                    save = { error("Unexpected write") }, dismiss = { editing.value = false }, saved = { error("Unexpected save") })
            }
        }
        ui.onNodeWithText(app.getString(R.string.hub_edit_account)).performScrollTo().performClick()
        awaitNode(hasText("Demo") and hasSetTextAction())
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun hanimeDetailShowsOnlyKnownSubscriberCountsForTheActiveIdentity() {
        val member = com.hanestl.flule34.account.Profile("73", "Demo H")
        val current = androidx.compose.runtime.mutableStateOf(member)
        ui.setContent {
            OfflineReviewTheme {
                Section(Site.HANIME.accountTitle, { error("Unexpected back") }) {
                    ProfileDetailBody(Site.HANIME, "73", current.value, false, false,
                        onRefresh = {}, open = { error("Unexpected navigation") }, onLogout = { error("Unexpected logout") }) {}
                }
            }
        }
        val zero = app.getString(R.string.hub_hanime_subscribers, "0")
        val known = app.getString(R.string.hub_hanime_subscribers, "74192")
        ui.onNodeWithText(zero).assertDoesNotExist()
        ui.runOnIdle { current.value = member.copy(subscriberCount = 0L) }
        ui.onNodeWithText(zero).assertIsDisplayed()
        ui.runOnIdle { current.value = member.copy(subscriberCount = 74192L) }
        ui.onNodeWithText(known).assertIsDisplayed()
        captureOfflineReview("hanime-profile-detail")
        ui.runOnIdle { current.value = current.value.copy(id = "99") }
        ui.onNodeWithText(known).assertDoesNotExist()
    }

    @Test fun accountDetailShowsOnlyMatchingIdentityAndSiteLinks() {
        val selected = androidx.compose.runtime.mutableStateOf(Site.R34)
        val demo = com.hanestl.flule34.account.Profile("42", "Demo", subscribers = "123 subscribers")
        var opened = ""
        ui.setContent {
            OfflineReviewTheme {
                val site = selected.value
                Section(site.accountTitle, { error("Unexpected back") }) {
                    ProfileDetailBody(site, if (site == Site.R34) "42" else "73", demo, false, false,
                        onRefresh = {}, open = { opened = it }, onLogout = { error("Unexpected logout") }) {}
                }
            }
        }
        val header = hasAnyAncestor(hasTestTag("section-header"))
        val title = ui.onNode(hasText(app.getString(R.string.hub_r34_account)) and header).assertIsDisplayed()
        val initial = title.getUnclippedBoundsInRoot()
        ui.onNodeWithText("Demo").assertIsDisplayed()
        ui.onNodeWithText("123 subscribers").assertIsDisplayed()
        captureOfflineReview("r34-profile-detail")
        ui.onNodeWithText(app.getString(R.string.hub_public_page)).performScrollTo().performClick()
        ui.runOnIdle { check(opened == "/members/42/") }
        ui.onNodeWithText(app.getString(R.string.hub_messages)).performScrollTo().performClick()
        check(title.assertIsDisplayed().getUnclippedBoundsInRoot() == initial)
        ui.runOnIdle { check(opened == "/my/messages/"); selected.value = Site.HANIME }
        ui.onNode(hasText(app.getString(R.string.hub_hanime_account)) and header).assertIsDisplayed()
        ui.onNodeWithText("Demo").assertDoesNotExist()
        ui.onNodeWithText("123 subscribers").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.hub_messages)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.hub_user_id, "73")).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.hub_public_page)).performScrollTo().performClick()
        ui.runOnIdle { check(opened == "/user/73") }
    }

    @Test fun libraryPickerCommitsOnlyWhenDoneAndKeepsSelectionsWhileSearching() {
        val rows = listOf(com.hanestl.flule34.storage.LocalLibrary(1, "Archive", 1),
            com.hanestl.flule34.storage.LocalLibrary(2, "Watch later", 0))
        val visible = androidx.compose.runtime.mutableStateOf(true)
        val writes = mutableListOf<com.hanestl.flule34.storage.FolderSelection>()
        ui.setContent {
            MaterialTheme {
                Text("Offline")
                if (visible.value) com.hanestl.flule34.storage.LibrarySelection({ visible.value = false },
                    load = { rows to setOf(1L) }, create = { error("Unexpected create") },
                    rename = { _, _ -> error("Unexpected rename") }, save = { writes.add(it) })
            }
        }
        awaitNode(hasText("Archive"))
        ui.onNodeWithText("Archive").assertIsSelected()
        ui.onNodeWithText("Watch later").assertIsNotSelected()
        if (InstrumentationRegistry.getArguments().getString("haruCapturePicker") == "true") {
            check(app.packageName.endsWith(".nativedebug"))
            ui.onNodeWithText("Archive").assertIsDisplayed()
            check(android.os.Build.VERSION.SDK_INT >= 29)
            val bitmap = ui.runOnIdle {
                val activityRoot = ui.activity.window.decorView.rootView
                val sheet = android.view.inspector.WindowInspector.getGlobalWindowViews().single {
                    it !== activityRoot && it.isShown && it.hasWindowFocus() && it.context.packageName == app.packageName
                }
                android.graphics.Bitmap.createBitmap(sheet.width, sheet.height, android.graphics.Bitmap.Config.ARGB_8888)
                    .also { sheet.draw(android.graphics.Canvas(it)) }
            }
            File(app.getExternalFilesDir(null), "picker-review.png").outputStream().use { stream ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        ui.onNodeWithText("Watch later").performClick()
        ui.onNodeWithText("Archive").assertIsSelected().performClick()
        ui.onNodeWithText("Watch later").assertIsSelected()
        ui.onNode(hasSetTextAction()).performTextInput("Archive")
        ui.onNodeWithText("Watch later").assertDoesNotExist()
        ui.onNode(hasText("Archive") and !hasSetTextAction()).assertIsNotSelected()
        ui.runOnIdle { check(visible.value && writes.isEmpty()) }
        ui.onNodeWithText(app.getString(R.string.account_done)).performClick()
        ui.runOnIdle {
            check(!visible.value && writes.single().added == setOf(2L) && writes.single().removed == setOf(1L))
        }
    }

    @Test fun defaultFolderPreselectedAndCancelDoesNotWrite() {
        var closed = false
        val default = com.hanestl.flule34.storage.LocalLibrary(7L, "Default", 0, isDefault = true)
        ui.setContent {
            MaterialTheme {
                com.hanestl.flule34.storage.LibrarySelection({ closed = true }, { listOf(default) to emptySet() },
                    { error("Unexpected create") }, { _, _ -> error("Unexpected rename") }) { error("Unexpected save") }
            }
        }
        awaitNode(hasText("Default"))
        ui.onNodeWithText("Default").assertIsSelected().performClick()
        ui.onNodeWithText("Default").assertIsNotSelected()
        ui.onNodeWithText(app.getString(R.string.storage_cancel)).performClick()
        ui.runOnIdle { check(closed) }
    }

    @Test fun localDetailAndScopeSwitchIgnoreLateTapsInBothOrders() {
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.LibraryScopes(
                    mapOf("libraryOrder" to "local,rule34video,hanime"), {}, {},
                    account = { site -> Text("Offline ${site.name}") },
                    shelf = { item, _ -> Text("Offline ${item.name}") },
                    downloads = { Text("Offline downloads") },
                ) { opened, select ->
                    if (opened == null) Column {
                        androidx.compose.material3.TextButton({ select(7L) }) { Text("Archive") }
                        androidx.compose.material3.TextButton({ select(8L) }) { Text("Collection") }
                    } else androidx.compose.material3.TextButton({ select(null) }) { Text("Close $opened") }
                }
            }
        }
        fun tap(label: String) = requireNotNull(ui.onNodeWithText(label).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
        val local = ui.onNodeWithText(app.getString(R.string.haru_local_device))
        ui.onNodeWithText(app.getString(R.string.libscope_history)).assertIsSelected()
        ui.onNodeWithText("Offline BROWSE").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.local_shelf_later)).performClick().assertIsSelected()
        ui.onNodeWithText("Offline LATER").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.storage_libraries)).performClick().assertIsSelected()
        for (site in Site.entries) {
            val switch = tap(site.label)
            val lateOpen = tap("Archive")
            ui.runOnIdle { switch(); lateOpen() }
            ui.onNodeWithText("Offline ${site.name}").assertIsDisplayed()
            ui.onNodeWithText(site.label).assertIsSelected()
            local.performClick()
            val open = tap("Archive")
            val other = tap("Collection")
            val lateSwitch = tap(site.label)
            val lateDownloads = tap(app.getString(R.string.libscope_downloads))
            ui.runOnIdle { open(); other(); lateSwitch(); lateDownloads() }
            local.assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.storage_libraries)).assertDoesNotExist()
            ui.onNodeWithText("Close 7").assertIsDisplayed().performClick()
            local.assertIsSelected()
            ui.onNodeWithText(app.getString(R.string.storage_libraries)).assertIsSelected()
            ui.onNodeWithText("Archive").assertIsDisplayed()
            val downloads = tap(app.getString(R.string.libscope_downloads))
            val lateDetail = tap("Collection")
            ui.runOnIdle { downloads(); lateDetail() }
            ui.onNodeWithText("Offline downloads").assertIsDisplayed()
            local.assertIsSelected()
            ui.onNodeWithText(app.getString(R.string.libscope_downloads)).assertIsSelected()
            ui.onNodeWithText(app.getString(R.string.storage_libraries)).performClick()
            ui.onNodeWithText("Archive").assertIsDisplayed()
            ui.onNodeWithText("Close 8").assertDoesNotExist()
        }
    }

    @Test fun localOverviewKeepsSearchAcrossEmptyLibraryAndBack() {
        val opened = androidx.compose.runtime.mutableStateOf<Long?>(null)
        val rows = listOf(com.hanestl.flule34.storage.LocalLibrary(7, "Archive", 0),
            com.hanestl.flule34.storage.LocalLibrary(8, "Watch later", 0))
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.storage.LocalLibraryScreen({ error("Unexpected video") }, opened.value,
                    { opened.value = it }, loadLibraries = { rows }, loadVideos = { emptyList() })
            }
        }
        awaitNode(hasText("Archive"))
        val create = ui.onNodeWithText(app.getString(R.string.libscope_create)).getUnclippedBoundsInRoot()
        val menu = ui.onNodeWithContentDescription(app.getString(R.string.storage_menu)).getUnclippedBoundsInRoot()
        check(create.bottom <= menu.top && create.right >= menu.right - 1.dp)
        captureOfflineReview("local-overview")
        ui.onNode(hasSetTextAction()).performTextInput("missing")
        ui.onNodeWithText(app.getString(R.string.libscope_no_results)).assertIsDisplayed()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_clear)).performClick()
        ui.onNodeWithText("Watch later").assertIsDisplayed()
        ui.onNode(hasSetTextAction()).performTextInput("arch")
        ui.onNodeWithText("Watch later").assertDoesNotExist()
        ui.onNodeWithText("Archive").performClick()
        awaitNode(hasText(app.getString(R.string.storage_library_empty)))
        val title = ui.onNodeWithText("Archive").getUnclippedBoundsInRoot()
        check(kotlin.math.abs(title.left.value - 72f) < 1.1f)
        captureOfflineReview("local-empty-detail")
        ui.onNodeWithContentDescription(app.getString(R.string.storage_back)).performClick()
        awaitNode(hasText("Archive"))
        ui.onNode(hasSetTextAction()).assertTextContains("arch")
        ui.onNodeWithText("Watch later").assertDoesNotExist()
    }

    @Test fun libraryDetailRestoresQueryFilterAndScrollAfterVideo() {
        check(app.packageName.endsWith(".nativedebug"))
        val rows = List(45) { Video(Site.R34, "demo-$it", "Sample $it", "", rating = 95) }
        val viewing = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            MaterialTheme {
                val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                if (viewing.value) Text("Video placeholder", Modifier.fillMaxSize())
                else holder.SaveableStateProvider("library") {
                    com.hanestl.flule34.account.LibraryScopes(emptyMap<String, Any>(), { viewing.value = true }, {}) { id, select ->
                        com.hanestl.flule34.storage.LocalLibraryScreen({ viewing.value = true }, id, select,
                            loadLibraries = { listOf(com.hanestl.flule34.storage.LocalLibrary(7, "Demo library", rows.size)) },
                            loadVideos = { rows })
                    }
                }
            }
        }
        val local = hasText(app.getString(R.string.haru_local_device))
        val tab = hasText(app.getString(R.string.libscope_downloads))
        ui.onNodeWithText(app.getString(R.string.storage_libraries)).performClick()
        awaitNode(hasText("Demo library"))
        ui.onNode(local).assertIsDisplayed()
        ui.onNode(tab).assertIsDisplayed()
        ui.onNodeWithText("Demo library").performClick()
        ui.onNode(local).assertDoesNotExist()
        ui.onNode(tab).assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextInput("Sample")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_rating)).performScrollTo().performClick()
        ui.onNodeWithText("90%").performClick()
        ui.onNodeWithText(app.getString(R.string.feed_apply)).performScrollTo().performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        val item = hasText("Sample 20")
        ui.onNode(item).assertIsDisplayed()
        val y = ui.onNode(item).fetchSemanticsNode().boundsInRoot.top
        ui.onNode(item).performClick()
        ui.onNodeWithText("Video placeholder").assertExists()
        ui.runOnIdle { viewing.value = false }
        awaitNode(item)
        ui.onNode(hasSetTextAction()).assertTextContains("Sample")
        ui.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()
        check(kotlin.math.abs(ui.onNode(item).fetchSemanticsNode().boundsInRoot.top - y) < 3f)
        if (InstrumentationRegistry.getArguments().getString("haruCaptureLibrary") == "true") {
            val image = captureRoot()
            File(app.getExternalFilesDir(null), "library-review.png").outputStream().use { stream ->
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        ui.onNodeWithContentDescription(app.getString(R.string.storage_back)).performClick()
        ui.onNode(local).assertIsDisplayed()
        ui.onNode(tab).assertIsDisplayed()
    }

    @Test fun libraryFilterResetIsStagedAndDoesNotEraseSearch() {
        val initial = com.hanestl.flule34.account.PlaylistFilter(query = "demo", minRating = 90)
        val filter = androidx.compose.runtime.mutableStateOf(initial)
        ui.setContent {
            MaterialTheme {
                Column {
                    com.hanestl.flule34.storage.LocalLibraryHeader("Offline", filter.value, {}) { filter.value = it }
                }
            }
        }
        fun openFilter() {
            ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
            awaitNode(hasText(app.getString(R.string.storage_filter_title)))
        }
        openFilter()
        ui.onNodeWithText(app.getString(R.string.feed_reset)).performScrollTo().performClick()
        ui.runOnIdle { check(filter.value == initial) }
        pressDialogBack(isDialog())
        ui.waitUntil(5000) { ui.onAllNodesWithText(app.getString(R.string.storage_filter_title)).fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle { check(filter.value == initial) }
        openFilter()
        ui.onNodeWithText(app.getString(R.string.feed_reset)).performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.feed_apply)).performScrollTo().performClick()
        ui.runOnIdle { check(filter.value == initial.resetFilters()) }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_clear)).performClick()
        ui.runOnIdle { check(!filter.value.active) }
    }

    @Test fun localGridKeepsSameNumberedVideosSeparateAcrossSites() {
        val items = listOf(Video(Site.R34, "42", "First", ""), Video(Site.HANIME, "42", "Second", ""))
        val columns = mutableIntStateOf(2)
        var opened: Video? = null
        ui.setContent {
            MaterialTheme {
                com.hanestl.flule34.storage.LocalVideoGrid(items, columns.intValue, true, false,
                    onVideo = { opened = it }, remove = { error("Unexpected removal") })
            }
        }
        val covers = ui.onAllNodesWithTag("feed-cover")
        covers.assertCountEquals(2)
        val first = covers[0].fetchSemanticsNode().boundsInRoot
        val second = covers[1].fetchSemanticsNode().boundsInRoot
        check(first.right <= second.left && first.top == second.top)
        covers[1].performClick()
        ui.runOnIdle { check(opened == items[1]); columns.intValue = 1 }
        check(covers[0].fetchSemanticsNode().boundsInRoot.width > first.width)
        ui.onNodeWithContentDescription(app.getString(R.string.storage_remove)).assertDoesNotExist()
    }

    @Test fun localLibraryNameFocusAndImeRespectCharacterBoundary() {
        val saves = mutableListOf<String>()
        var dismissed = false
        ui.setContent {
            MaterialTheme {
                com.hanestl.flule34.storage.NameDialog("", { dismissed = true }) { saves.add(it) }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.assertIsFocused().performTextReplacement("   ")
        input.performImeAction()
        ui.runOnIdle { check(saves.isEmpty() && !dismissed) }
        val limit = "a".repeat(39) + "\uD83C\uDFAC"
        input.performTextReplacement(limit + "x")
        ui.onNodeWithText("40/40").assertIsDisplayed()
        input.performImeAction()
        ui.runOnIdle { check(saves == listOf(limit) && dismissed) }
    }

    @Test fun localLibraryRenameCanCancelWithoutSaving() {
        var dismissed = false
        ui.setContent {
            MaterialTheme {
                com.hanestl.flule34.storage.NameDialog("Original", { dismissed = true }) { error("Unexpected save") }
            }
        }
        ui.onNodeWithText(app.getString(R.string.storage_rename_title)).assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertTextContains("Original").performTextReplacement("Other")
        ui.onNodeWithText(app.getString(R.string.storage_cancel)).performClick()
        ui.runOnIdle { check(dismissed) }
    }

    @Test fun providerEdgeDragScrollsBeforeDropAndCancelDoesNotWrite() {
        val rows = List(12) { Provider(id = "$it", name = "Sample $it") }
        var writes = 0
        lateinit var scroll: androidx.compose.foundation.ScrollState
        ui.setContent {
            MaterialTheme {
                scroll = rememberScrollState()
                val viewport = androidx.compose.runtime.remember { com.hanestl.flule34.translate.ProviderViewport(scroll) }
                Column(Modifier.height(240.dp).verticalScroll(scroll)) {
                    ProviderCards(rows, false, { false }, { writes++ }, {}, {}, {}, {}, viewport)
                }
            }
        }
        val card = ui.onNodeWithTag("provider-0")
        card.assertIsDisplayed()
        ui.mainClock.autoAdvance = false
        try {
            card.performTouchInput {
                down(center)
                advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100L)
                moveTo(center.copy(y = scroll.viewportSize - 2f))
            }
            ui.mainClock.advanceTimeBy(650L)
            ui.runOnIdle { check(scroll.value > 0 && writes == 0) }
        } finally {
            ui.onRoot().performTouchInput { cancel() }
            ui.mainClock.autoAdvance = true
        }
        ui.runOnIdle { check(writes == 0) }
    }

    @Test fun providerLongPressCommitsOnlyOnDropAndMenuTargetsMovedCard() {
        val original = listOf(Provider(id = "a", name = "Alpha"), Provider(id = "b", name = "Beta"))
        val rows = androidx.compose.runtime.mutableStateOf(original)
        var writes = 0
        var copied = ""
        ui.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ProviderCards(rows.value, false, { false }, { writes++; rows.value = it },
                        edit = { error("Unexpected edit") }, remove = { error("Unexpected removal") },
                        duplicate = { copied = it.id }, test = { error("Unexpected connection") })
                    Text("End", Modifier.height(900.dp))
                }
            }
        }
        val card = ui.onNodeWithTag("provider-a")
        fun drag(abort: Boolean) = card.performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100L)
            moveTo(center.copy(y = center.y + height * 0.9f))
            if (abort) cancel() else up()
        }
        drag(true)
        ui.runOnIdle { check(writes == 0 && rows.value == original) }
        drag(false)
        ui.runOnIdle { check(writes == 1 && rows.value == original.reversed()) }
        ui.onNode(hasContentDescription(app.getString(R.string.libscope_more_actions)) and
            hasAnyAncestor(hasTestTag("provider-a")), useUnmergedTree = true).performClick()
        ui.onNodeWithText(app.getString(R.string.translate_copy)).performClick()
        ui.runOnIdle { check(copied == "a" && writes == 1) }
    }

    @Test fun translationChoicesStayIndependentAcrossLanguageChanges() {
        val current = androidx.compose.runtime.mutableStateOf(Options())
        var returned = false
        ui.setContent {
            OfflineReviewTheme {
                Section(R.string.hub_translation, { returned = true }) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        TranslationPreferences(current.value) { current.value = it }
                    }
                }
            }
        }
        val header = ui.onNodeWithTag("section-header").assertHeightIsEqualTo(56.dp)
        val title = ui.onNodeWithText(app.getString(R.string.hub_translation)).assertIsDisplayed()
        val initial = title.getUnclippedBoundsInRoot()
        val target = ui.onNodeWithContentDescription(app.getString(R.string.translate_target_title))
        check(target.assertIsDisplayed().getUnclippedBoundsInRoot().top >= header.getUnclippedBoundsInRoot().bottom)
        captureOfflineReview("settings-translation-preferences")
        fun mode(kind: String, label: Int) = ui.onNode(hasText(app.getString(label)) and
            hasAnyAncestor(hasTestTag("mode-$kind")))
        for (kind in listOf("title", "category", "tag")) {
            mode(kind, R.string.translate_bilingual).assertIsSelected()
            ui.onNodeWithTag("automatic-$kind").assertIsOff()
        }
        mode("category", R.string.translate_original).performScrollTo().performClick()
        mode("title", R.string.translate_translation).performScrollTo().performClick()
        ui.onNodeWithTag("automatic-tag").performScrollTo().performClick().assertIsOn()
        check(title.getUnclippedBoundsInRoot() == initial)
        captureOfflineReview("settings-translation-automatic")
        target.performScrollTo().performClick()
        ui.onNodeWithText("日本語").performClick()
        ui.runOnIdle {
            val options = current.value
            check(options.target == "ja" && options.automatic == setOf("tag"))
            check(options.mode("category") == "originalOnly" && options.mode("title") == "chineseOnly")
            check(options.mode("tag") == "bilingual")
        }
        target.assertIsDisplayed()
        mode("category", R.string.translate_original).assertIsSelected()
        mode("title", R.string.translate_translation).assertIsSelected()
        mode("tag", R.string.translate_bilingual).assertIsSelected()
        ui.onNodeWithTag("automatic-tag").assertIsOn()
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
        ui.runOnIdle { check(returned) }
    }

    @Test fun privacyOnlyOffersLocalActionsWhenSignedIn() {
        val accounts = mapOf("account_R34_id" to "42", "account_HANIME_id" to "73")
        val routes = mutableListOf<String>()
        ui.setContent { OfflineReviewTheme { SettingsScreen(SettingsGroup.Privacy, accounts) { routes += it } } }
        for (page in PrivacyPage.entries) {
            ui.onNodeWithText(app.getString(page.title)).performScrollTo().performClick()
        }
        ui.runOnIdle { check(routes == PrivacyPage.entries.map { it.route }) }
        ui.onNodeWithText(app.getString(R.string.diag_title)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.hub_logout_action), substring = true).assertDoesNotExist()
    }

    @Test fun privacySearchSelectionClosesOnAccountSwitch() {
        val accounts = androidx.compose.runtime.mutableStateOf(mapOf("account_R34_id" to "42"))
        val search = PrivacyAction.SEARCH
        ui.setContent { OfflineReviewTheme {
            val entries = searchScopes(accounts.value)
            val prompt = androidx.compose.runtime.remember(entries) { androidx.compose.runtime.mutableStateOf(true) }
            if (prompt.value && entries.any { !it.guest }) {
                PrivacyConfirmation(search, entries.associateWith { 1L }, { prompt.value = false }) { error("Unexpected clear") }
            }
        } }
        val hint = ui.onNodeWithText(app.getString(R.string.privacy_search_hint))
        val row = ui.onNodeWithText(app.getString(R.string.privacy_search, Site.R34.label))
        row.performScrollTo().performClick().assertIsOn()
        ui.runOnIdle { accounts.value = mapOf("account_R34_id" to "73") }
        row.assertIsOff()
        ui.runOnIdle { accounts.value = emptyMap() }
        hint.assertDoesNotExist()
    }

    @Test fun privacySeparatesSitesAndCancelsWithoutClearing() {
        val values = mapOf("account_HANIME_id" to "123")
        val counts = searchScopes(values).associateWith { 1L }
        val open = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent { MaterialTheme {
            if (open.value) PrivacyConfirmation(PrivacyAction.SEARCH, counts, { open.value = false }) { error("Unexpected clear") }
        } }
        val clear = ui.onNodeWithText(app.getString(R.string.feed_clear))
        clear.assertIsNotEnabled()
        ui.onNodeWithText(app.getString(R.string.privacy_search, Site.R34.label)).assertDoesNotExist()
        val signedIn = ui.onNodeWithText(app.getString(R.string.privacy_search, Site.HANIME.label))
        val guest = ui.onNodeWithText(app.getString(R.string.device_clear_search, Site.HANIME.label))
        signedIn.performScrollTo().performClick().assertIsOn()
        guest.performScrollTo().assertIsOff().performClick().assertIsOn()
        clear.assertIsEnabled()
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        clear.assertDoesNotExist()
    }

    @Test fun hiddenInstallReportsItsVersionEvenWhileCheckingAgain() {
        val sample = Release("9.1.0", "offline", "offline", "a".repeat(64), 1, "Old notes")
        val download = kotlinx.coroutines.CompletableDeferred<Unit>()
        val lookup = kotlinx.coroutines.CompletableDeferred<Release?>()
        ui.setContent {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val flow = androidx.compose.runtime.remember { UpdateInstallFlow(scope, { true }) { download.await() } }
            androidx.compose.runtime.LaunchedEffect(flow) {
                flow.prompt = sample
                flow.start(sample) { error("Unexpected permission request") }
                flow.dismissPrompt()
            }
            OfflineReviewTheme {
                UpdatePage(null, UpdateInstaller(flow) {}) { lookup.await() }
            }
        }
        awaitNode(hasText(app.getString(R.string.haru_updating_version, sample.version)))
        val message = app.getString(R.string.haru_install_failed_version, sample.version)
        ui.runOnIdle { download.completeExceptionally(java.io.IOException()) }
        awaitNode(hasText(message))
        ui.runOnIdle { lookup.completeExceptionally(java.io.IOException()) }
        awaitNode(hasText(app.getString(R.string.haru_check_failed)))
        ui.onNodeWithText(message).assertIsDisplayed()
    }

    @Test fun updatePageChecksOnceRetriesAndClearsOldRelease() {
        check(BuildConfig.DEBUG)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val sample = Release("9.1.0", "https://example.invalid", "offline", "a".repeat(64), 1, "Offline release notes")
        var calls = 0
        var backs = 0
        ui.setContent {
            OfflineReviewTheme {
                Section(R.string.haru_updates, { backs++ }) {
                    UpdatePage(null) {
                        when (++calls) {
                            1 -> { gate.await(); error("Offline") }
                            2 -> sample
                            else -> null
                        }
                    }
                }
            }
        }
        val back = ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back))
        back.assertIsDisplayed()
        val retry = ui.onNodeWithText(app.getString(R.string.haru_recheck))
        retry.assertDoesNotExist()
        ui.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        ui.runOnIdle { check(calls == 1); gate.complete(Unit) }
        awaitNode(hasText(app.getString(R.string.haru_check_failed)))
        captureOfflineReview("settings-update-failed")
        retry.performScrollTo().performClick()
        awaitNode(hasText(sample.notes))
        ui.onNodeWithText(app.getString(R.string.haru_view_release)).assertHasClickAction()
        ui.onNodeWithText(app.getString(R.string.haru_install)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.haru_check_failed)).assertDoesNotExist()
        captureOfflineReview("settings-update-available")
        retry.performScrollTo().performClick()
        awaitNode(hasText(app.getString(R.string.haru_current)))
        ui.onNodeWithText(sample.notes).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.haru_view_release)).assertDoesNotExist()
        captureOfflineReview("settings-update-current")
        back.performClick()
        ui.runOnIdle { check(calls == 3 && backs == 1) }
    }

    @Test fun offlineSupportDocumentsOpenFromProfile() {
        check(app.packageName.endsWith(".nativedebug"))
        ui.setContent { HaruRoot { _, _ -> Text("offline") } }
        val profile = hasText(app.getString(R.string.haru_profile)) and hasClickAction()
        awaitNode(profile)
        ui.onNode(profile).performClick()
        val about = hasText(app.getString(R.string.haru_about)) and hasClickAction()
        awaitNode(about)
        ui.onNode(about).performScrollTo().performClick()
        val licenses = hasText(app.getString(R.string.support_licenses)) and hasClickAction()
        awaitNode(licenses)
        ui.onNodeWithText(app.getString(R.string.haru_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
            .assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.haru_check)).assertHasClickAction()
        ui.onNodeWithText(app.getString(R.string.haru_source_title)).assertHasClickAction()
        ui.onNode(licenses).performScrollTo().performClick()
        awaitNode(hasText("MIT License", substring = true) and hasText("jsoup", substring = true))
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
        ui.onNodeWithText(app.getString(R.string.support_privacy)).assertDoesNotExist()
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
        val data = hasText(app.getString(R.string.hub_privacy)) and hasClickAction()
        awaitNode(data)
        ui.onNode(data).performScrollTo().performClick()
        val privacy = hasText(app.getString(R.string.support_privacy)) and hasClickAction()
        awaitNode(privacy)
        ui.onNode(privacy).performScrollTo().performClick()
        awaitNode(hasText("HaRu 隐私说明", substring = true))
    }

    @Test fun shortHomeAutoFillsWithoutPrefetchAndStopsAtEndOnReturn() {
        val timeline = Timeline()
        val state = FeedState()
        val calls = mutableListOf<Int>()
        val visible = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent {
            OfflineReviewTheme {
                if (visible.value) {
                    val channels = com.hanestl.flule34.feed.homeChannels(Site.R34)
                    val listing = Listing(Site.R34, channels[1], "", Filters(), "")
                    VideoTimeline(app, state, Site.R34, channels, listing, timeline, {},
                        columns = 2, hidden = false, preview = false, prefetch = false, onVerify = {},
                        fetch = { page ->
                            calls.add(page)
                            if (page > 3) emptyList() else listOf(Video(Site.R34, "$page", "Offline $page", ""))
                        })
                }
            }
        }
        awaitNode(hasText("Offline 1"))
        ui.waitUntil(5000) { calls.size == 4 }
        ui.runOnIdle { check(calls == listOf(1, 2, 3, 4)); visible.value = false }
        ui.onNodeWithText("Offline 1").assertDoesNotExist()
        ui.runOnIdle { visible.value = true }
        awaitNode(hasText("Offline 1"))
        ui.runOnIdle { check(calls == listOf(1, 2, 3, 4)) }
        captureOfflineReview("home-short-return")
    }

    @Test fun filteredVideoSearchShowsTimeoutThenConfirmedEmptyAfterRetry() {
        val state = FeedState().apply { search = true; commitSearch("Sample") }
        val listing = Listing(Site.R34, null, state.query, Filters().set("duration_from", "60"), "")
        val timeline = Timeline()
        val match = Video(Site.R34, "1", "Original", "")
        var attempts = 0
        ui.setContent {
            OfflineReviewTheme {
                VideoTimeline(app, state, Site.R34, emptyList(), listing, timeline, {},
                    columns = 1, hidden = false, preview = false, prefetch = false, onVerify = {},
                    emptyMessage = R.string.feed_search_empty, fetch = { page ->
                        attempts++
                        listing.loadFeedPage(page, { listOf(match) }) { _, text, _, _ ->
                            if (attempts == 1 && text == listing.query) throw java.net.SocketTimeoutException()
                            emptyList()
                        }
                    })
            }
        }
        val empty = app.getString(R.string.feed_search_empty)
        val retry = app.getString(R.string.feed_retry)
        awaitNode(hasText(app.getString(R.string.feed_timeout)))
        ui.onNodeWithText(empty).assertDoesNotExist()
        ui.onNodeWithText(retry).performClick()
        awaitNode(hasText(empty))
        ui.onNodeWithText(retry).assertDoesNotExist()
        ui.runOnIdle { check(attempts == 2 && timeline.failed == 0) }
        captureOfflineReview("search-empty")
    }

    @Test fun hanimeHandshakeRetryShowsVerificationOnlyForChallenge() {
        val timeline = Timeline()
        val state = FeedState()
        val listing = Listing(Site.HANIME, null, "offline", Filters(), "")
        val pages = mutableListOf<Int>()
        var verified = 0
        ui.setContent {
            MaterialTheme {
                VideoTimeline(app, state, Site.HANIME, emptyList(), listing, timeline, {},
                    columns = 1, hidden = true, preview = false, prefetch = false,
                    onVerify = { verified++; timeline.request(false) },
                    fetch = { page ->
                        pages += page
                        when (pages.size) {
                            1 -> throw javax.net.ssl.SSLHandshakeException("offline")
                            2 -> throw VerificationRequired(Site.HANIME.base)
                            else -> emptyList()
                        }
                    })
            }
        }
        val secure = app.getString(R.string.feed_secure_error)
        val verify = app.getString(R.string.feed_verify)
        val retry = app.getString(R.string.feed_retry)
        awaitNode(hasText(secure))
        ui.onNodeWithText(verify).assertDoesNotExist()
        ui.onNodeWithText(retry).assertIsDisplayed().performClick()
        awaitNode(hasText(verify))
        ui.onNodeWithText(secure).assertDoesNotExist()
        ui.onNodeWithText(verify).performClick()
        awaitNode(hasText(app.getString(R.string.feed_empty)))
        ui.onNodeWithText(verify).assertDoesNotExist()
        ui.onNodeWithText(retry).assertDoesNotExist()
        ui.runOnIdle { check(verified == 1 && pages == listOf(1, 1, 1)) }
    }

    @Test fun homeRangePresetAndClearPreserveOrientation() {
        val original = Filters().set("flag1", "2109")
        val filters = androidx.compose.runtime.mutableStateOf(original)
        ui.setContent { MaterialTheme { HomeRanges(filters.value) { filters.value = it } } }
        val duration = app.getString(R.string.feed_home_duration)
        val medium = app.getString(R.string.feed_home_medium)
        ui.onNodeWithText(duration).performClick()
        ui.onNodeWithText(medium).performClick()
        ui.runOnIdle {
            check(filters.value == original.set("duration_from", "300").set("duration_to", "1200"))
        }
        ui.onNodeWithText(medium).performClick()
        ui.onNodeWithText(app.getString(R.string.feed_all)).performClick()
        ui.onNodeWithText(duration).assertIsDisplayed()
        ui.runOnIdle { check(filters.value == original) }
    }

    @Test fun cardAccountRowsRetryReadsWithoutChangingMembership() {
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        var reads = 0
        var writes = 0
        ui.setContent {
            OfflineReviewTheme {
                VideoActions(Video(site.value, "offline", "Offline sample", ""), {}, signedIn = true,
                    loadDetail = { _, item -> Detail(item, emptyList()) },
                    cached = { _, _ -> com.hanestl.flule34.account.R34Buttons() },
                    fetch = {
                        if (++reads % 2 == 1) error("Offline")
                        com.hanestl.flule34.account.Actions(favorite = true, liked = true)
                    }, favorite = { _, _ -> writes++ }) { error("Unexpected dismissal") }
            }
        }
        for ((index, target) in listOf(Site.R34, Site.HANIME).withIndex()) {
            ui.runOnIdle { site.value = target }
            val manage = if (target == Site.R34) R.string.card_manage_favorite else R.string.card_manage_saved
            val button = ui.onNodeWithText(app.getString(manage)).performScrollTo().assertIsDisplayed()
            ui.runOnIdle { check(reads == 2 * index) }
            button.performClick()
            val retry = hasText(app.getString(R.string.account_retry))
            awaitNode(retry)
            ui.onNodeWithTag("menu-device").performScrollTo().assertIsDisplayed()
            ui.runOnIdle { check(reads == 2 * index + 1) }
            ui.onNode(retry).performScrollTo().performClick()
            val cancel = hasText(app.getString(R.string.feed_cancel)) and hasAnyAncestor(isDialog())
            awaitNode(cancel)
            val action = if (target == Site.R34) R.string.card_unfavorite else R.string.card_unsave
            ui.onNodeWithTag("card-confirm-action").assertTextContains(app.getString(action)).assertIsEnabled()
            ui.runOnIdle { check(writes == 0) }
            ui.onNode(cancel).performClick()
            ui.waitUntil(5000) { ui.onAllNodes(cancel).fetchSemanticsNodes().isEmpty() }
            awaitNode(hasText(app.getString(action)))
            ui.onNodeWithText(app.getString(action)).assertHasClickAction()
            if (target == Site.HANIME) ui.onNodeWithText(app.getString(R.string.card_unlike)).assertHasClickAction()
        }
        ui.runOnIdle { check(reads == 4 && writes == 0) }
    }

    @Test fun videoShareChooserContainsOnlyPublicTextAndTitle() {
        val title = "Offline / 50%"
        for (site in Site.entries) {
            val path = if (site == Site.HANIME) "/watch?v=42" else "/video/42/example/"
            val sample = Video(site, "42", title, path + "#private", thumbnail = "file:///private/thumb.png")
            val chooser = requireNotNull(sample.shareChooser())
            check(chooser.action == Intent.ACTION_CHOOSER)
            check(chooser.getCharSequenceExtra(Intent.EXTRA_TITLE) == title)
            @Suppress("DEPRECATION")
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            check(send.action == Intent.ACTION_SEND && send.type == "text/plain")
            check(send.getStringExtra(Intent.EXTRA_TITLE) == title)
            check(send.getStringExtra(Intent.EXTRA_SUBJECT) == title)
            check(send.getStringExtra(Intent.EXTRA_TEXT) == "$title\n${site.base}$path")
            check(send.data == null && send.clipData == null && !send.hasExtra(Intent.EXTRA_STREAM))
            check(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0)
        }
        check(Video(Site.R34, "", "", "file:///private/test.mp4").shareChooser() == null)
    }

    @Test fun r34CardUsesSiteMenuBeforeOpeningLogin() = checkCardMenu(Site.R34)

    @Test fun hanimeCardUsesSiteMenuBeforeOpeningLogin() = checkCardMenu(Site.HANIME)

    private fun checkCardMenu(site: Site) {
        check(app.packageName.endsWith(".nativedebug"))
        val sample = Video(site, "offline-${UUID.randomUUID()}", "Offline sample", "")
        val visible = androidx.compose.runtime.mutableStateOf(true)
        setLoginContent {
            MaterialTheme {
                if (visible.value) VideoActions(sample, { error("Unexpected navigation") },
                    loadDetail = { _, item -> Detail(item, emptyList()) }, signedIn = false) { visible.value = false }
            }
        }
        val rows = listOf(R.string.device_favorite, R.string.device_later, R.string.downloads_add, R.string.haru_share)
        awaitNode(hasText(app.getString(rows.first())))
        val positions = rows.map { id ->
            ui.onNodeWithText(app.getString(id)).assertHasClickAction().assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot.top
        }
        check(positions.zipWithNext().all { (a, b) -> a < b })
        // In English, both the device and website call this action “Watch later”.
        val website = hasAnyAncestor(hasTestTag("menu-site"))
        val device = hasAnyAncestor(hasTestTag("menu-device"))
        ui.onNode(device and hasText(app.getString(R.string.device_later))).assertHasClickAction()
        ui.onNode(website and hasText(app.getString(R.string.account_login))).assertHasClickAction()
        for (id in listOf(R.string.account_lists, R.string.account_saved, R.string.card_manage_favorite,
            R.string.card_manage_like, R.string.card_manage_saved)) {
            ui.onNode(website and hasText(app.getString(id))).assertDoesNotExist()
        }
        val sheet = hasTestTag("signin-${site.name}")
        val shelf = com.hanestl.flule34.storage.LocalShelf.LATER
        try {
            ui.onNodeWithText(app.getString(R.string.device_favorite)).performClick()
            val done = hasText(app.getString(R.string.account_done))
            awaitNode(done)
            ui.onNode(done).performClick()
            ui.waitUntil(5000) { !visible.value }
            val ids = runBlocking { app.store.libraryIds(sample) }
            check(ids.single() == runBlocking { app.store.libraries().single { it.isDefault }.id })
            ui.runOnIdle { visible.value = true }
            val action = hasText(app.getString(R.string.device_later)) and isEnabled()
            awaitNode(action)
            ui.onNode(action).performScrollTo().performClick()
            ui.waitUntil(5000) { !visible.value }
            ui.onNode(sheet).assertDoesNotExist()
            runBlocking { check(app.store.containsLocal(shelf, sample)) }
        } finally {
            runBlocking {
                app.store.setLocal(shelf, sample, false)
                app.store.updateMembership(sample, emptySet(), app.store.libraryIds(sample))
            }
        }
        ui.runOnIdle { visible.value = true }
        val action = hasText(app.getString(R.string.account_login))
        awaitNode(action)
        ui.onNode(action).performScrollTo().performClick()
        assertLoginSurface(site)
        ui.onNodeWithText(app.getString(R.string.haru_share)).assertDoesNotExist()
        pressDialogBack(sheet)
        ui.waitUntil(5000) { !visible.value }
        ui.waitForIdle()
        ui.onNode(sheet).assertDoesNotExist()
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun previewPanelIsBottomAlignedAndRetriesWithoutOpeningVideo() {
        val sample = Video(Site.HANIME, "test", "Offline", "")
        var attempts = 0
        var opened = 0
        val visible = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent {
            MaterialTheme {
                if (visible.value) PreviewDialog(app, sample, { visible.value = false }, resolve = {
                    attempts++
                    if (attempts == 1) throw java.io.IOException("offline")
                    null
                }) { opened++ }
            }
        }
        val retry = hasText(app.getString(R.string.feed_retry))
        awaitNode(retry)
        val panel = ui.onNodeWithTag("preview-panel").fetchSemanticsNode().boundsInRoot
        val scrim = ui.onNodeWithTag("preview-scrim").fetchSemanticsNode().boundsInRoot
        check(panel.center.y > scrim.center.y && panel.width < scrim.width)
        check(kotlin.math.abs(panel.width / panel.height - 16f / 9f) < .02f)
        ui.onNode(retry).performClick()
        ui.waitUntil(5000) { attempts == 2 }
        awaitNode(retry)
        ui.onNodeWithTag("preview-scrim").performClick()
        ui.onNodeWithTag("preview-panel").assertDoesNotExist()
        ui.runOnIdle { check(opened == 0) }
    }

    @Test fun brokenCardCoverKeepsDurationAndClearsWhenCardChanges() {
        val sample = Video(Site.R34, "17", "Offline cover", "", thumbnail = "data:image/png;base64,AA==", duration = "1:23")
        val current = androidx.compose.runtime.mutableStateOf(sample)
        var opens = 0
        ui.setContent {
            OfflineReviewTheme {
                FeedTile(current.value, false, false, { opens++ }, { error("Unexpected preview") })
            }
        }
        val broken = hasTestTag("feed-cover-broken")
        awaitNode(broken)
        ui.onNode(broken).assertIsDisplayed().assertWidthIsEqualTo(42.dp)
        ui.onNodeWithText("1:23").assertIsDisplayed()
        captureOfflineReview("feed-broken-cover")
        ui.onNodeWithTag("feed-cover").performClick()
        ui.runOnIdle { check(opens == 1); current.value = sample.copy(thumbnail = "") }
        ui.onNode(broken).assertDoesNotExist()
    }

    @Test fun coverLongPressDoesNotOpenVideoOrBypassHiddenThumbnails() {
        val hidden = androidx.compose.runtime.mutableStateOf(false)
        var previews = 0
        var opens = 0
        val sample = Video(Site.R34, "", "Offline", "")
        ui.setContent {
            MaterialTheme {
                FeedTile(sample, hidden.value, true, { opens++ }, { previews++ })
            }
        }
        val cover = ui.onNodeWithTag("feed-cover")
        val canLongPress = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        cover.assert(canLongPress)
        cover.performTouchInput { longClick(durationMillis = 1100) }
        ui.runOnIdle { check(previews == 1 && opens == 0); hidden.value = true }
        cover.assert(!canLongPress)
        cover.performTouchInput { longClick(durationMillis = 1100) }
        ui.runOnIdle { check(previews == 1 && opens == 0) }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_home_actions))
            .performTouchInput { longClick(durationMillis = 1100) }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.runOnIdle { check(previews == 1 && opens == 0) }
        cover.performTouchInput { click() }
        ui.runOnIdle { check(previews == 1 && opens == 1) }
    }

    @Test fun cardStatsLongPressEditsTitleWithoutOpeningVideoOrPreview() {
        val sample = Video(Site.R34, "920187", "Offline card translation", "",
            views = "1200", rating = 92, publishedLabel = "2025-01-01")
        val compact = androidx.compose.runtime.mutableStateOf(false)
        var opens = 0
        ui.setContent {
            OfflineReviewTheme {
                FeedTile(sample, hidden = false, preview = true, open = { opens++ },
                    showPreview = { error("Unexpected preview") }, compact = compact.value)
            }
        }
        val editor = hasText(app.getString(R.string.translate_edit)) and hasAnyAncestor(isDialog())
        for (label in listOf("92%", sample.publishedLabel, "1.2K")) {
            val field = ui.onNodeWithText(label, useUnmergedTree = true)
            field.performTouchInput { longClick(durationMillis = 1100) }
            awaitNode(editor)
            ui.onNode(hasText(sample.title) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            ui.onNode(hasText(app.getString(android.R.string.cancel)) and hasAnyAncestor(isDialog())).performClick()
            ui.waitForIdle()
            ui.runOnIdle { check(opens == 0); compact.value = true }
        }
        ui.onNodeWithText("1.2K", useUnmergedTree = true).performTouchInput { click() }
        ui.runOnIdle { check(opens == 1) }
    }

    @Test fun cardMetadataChangesRowsWithoutReplacingMissingDateWithAuthor() {
        val sample = Video(Site.R34, "", "Offline card", "", duration = "2:10", author = "Test author",
            views = "1250", rating = 92, ratingVotes = 50, publishedLabel = "2025-01-01")
        val compact = androidx.compose.runtime.mutableStateOf(false)
        val video = androidx.compose.runtime.mutableStateOf(sample)
        var opened = 0
        ui.setContent {
            MaterialTheme {
                FeedTile(video.value, hidden = false, preview = false, open = { opened++ },
                    showPreview = { error("Preview is disabled") }, compact = compact.value)
            }
        }
        fun y(label: String) = ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center.y
        val rating = "92% (50)"
        val date = sample.publishedLabel
        ui.onNodeWithContentDescription(app.getString(R.string.feed_home_actions)).assertIsDisplayed()
        check(kotlin.math.abs(y(date) - y(rating)) < 3f)
        ui.runOnIdle { compact.value = true }
        check(y(date) < y(rating))
        ui.runOnIdle { video.value = sample.copy(publishedLabel = "") }
        ui.onNodeWithText(sample.author, useUnmergedTree = true).assertDoesNotExist()
        ui.onNodeWithText(sample.title).performClick()
        ui.runOnIdle { check(opened == 1) }
    }

    @Test fun homeSearchMenuKeepsDiscoveryAndFiltersSeparateFromChannelSelection() {
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        var state = FeedState()
        val filters = mutableListOf<Site>()
        ui.setContent {
            OfflineReviewTheme {
                val current = site.value
                val channels = com.hanestl.flule34.feed.homeChannels(current)
                Column(Modifier.fillMaxSize()) {
                    if (state.discovery || state.search) {
                        com.hanestl.flule34.feed.SearchHeader(state, current, state.searchFilters, state::back, {}, {}) {}
                    } else {
                        com.hanestl.flule34.feed.HomeHeader(state, current, channels) { filters.add(current) }
                    }
                }
            }
        }
        val discover = app.getString(R.string.feed_discover)
        val filter = app.getString(R.string.feed_filter)
        val search = ui.onNodeWithContentDescription(app.getString(R.string.feed_search))
        val back = ui.onNodeWithContentDescription(app.getString(R.string.feed_back))
        fun openMenu() {
            ui.onNodeWithContentDescription(discover).assertDoesNotExist()
            ui.onNodeWithContentDescription(filter).assertDoesNotExist()
            search.performTouchInput { longClick() }
            awaitNode(isPopup())
            ui.onNodeWithText(discover).assertIsDisplayed()
            ui.runOnIdle { check(!state.search && !state.discovery) }
        }
        for (target in Site.entries) {
            ui.runOnIdle { if (site.value != target) { state = FeedState(); site.value = target } }
            openMenu()
            ui.onNodeWithText(filter).assertIsDisplayed()
            capturePlaylistOverlay("home-menu-${target.name.lowercase()}", isPopup())
            ui.onNodeWithText(filter).performClick()
            ui.onNode(isPopup()).assertDoesNotExist()
            ui.runOnIdle { check(filters.single() == target && state.index == 1); filters.clear() }
            ui.onNodeWithText(app.getString(R.string.feed_following)).performClick()
            openMenu()
            ui.onNodeWithText(filter).assertDoesNotExist()
            ui.onNodeWithText(discover).performClick()
            back.assertIsDisplayed().performClick()
            ui.onNodeWithText(app.getString(R.string.feed_following)).assertIsSelected()
            search.performClick()
            ui.onNode(hasSetTextAction()).assertIsFocused()
            ui.onNodeWithContentDescription(filter).assertIsDisplayed()
            back.performClick()
            ui.runOnIdle { check(state.index == 0 && !state.search && !state.discovery && filters.isEmpty()) }
        }
    }

    @Test fun followingKeepsSelectedChannelAcrossSignInWithoutSharingAccountData() {
        check(app.packageName.endsWith(".nativedebug"))
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        val owner = androidx.compose.runtime.mutableStateOf<String?>(null)
        lateinit var current: FeedState
        setLoginContent {
            OfflineReviewTheme {
                val target = site.value
                val owners = Site.entries.associateWith { if (it == target) owner.value else null }
                val state = com.hanestl.flule34.feed.rememberFeedState(target, owners)
                current = state
                androidx.compose.runtime.key(state) {
                    val channels = com.hanestl.flule34.feed.homeChannels(target)
                    Column(Modifier.fillMaxSize()) {
                        com.hanestl.flule34.feed.HomeHeader(state, target, channels) {}
                        if (channels[state.index].following) {
                            if (owner.value == null) com.hanestl.flule34.feed.FollowingSignedOut(target) {
                                error("Unexpected login request")
                            } else Text("Offline subscriptions")
                        }
                    }
                }
            }
        }
        val following = ui.onNodeWithText(app.getString(R.string.feed_following))
        val detail = ui.onNodeWithText(app.getString(R.string.feed_home_following_detail))
        for (target in Site.entries) {
            ui.runOnIdle { site.value = target }
            following.assertIsNotSelected().performClick().assertIsSelected()
            ui.onNodeWithText(app.getString(R.string.feed_home_following)).assertIsDisplayed()
            if (target == Site.R34) detail.assertIsDisplayed() else detail.assertDoesNotExist()
            val guest = ui.runOnIdle { current }
            captureOfflineReview("home-following-${target.name.lowercase()}")
            ui.onNodeWithText(app.getString(R.string.account_login)).performClick()
            assertLoginSurface(target)
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(if (target == Site.R34) 2 else 0)
            ui.runOnIdle { owner.value = target.searchOwner("42") }
            ui.onNodeWithText("Offline subscriptions").assertIsDisplayed()
            following.assertIsSelected()
            assertLoginClosed()
            val account = ui.runOnIdle {
                check(current !== guest && current.channelScroll === guest.channelScroll)
                current.input = "Private draft"
                current.searchTimeline.next = 5
                current
            }
            ui.runOnIdle { owner.value = target.searchOwner("43") }
            following.assertIsSelected()
            ui.runOnIdle {
                check(current !== account && current.input.isEmpty() && current.searchTimeline.next == 1)
                owner.value = null
            }
            following.assertIsSelected()
            ui.onNodeWithText(app.getString(R.string.account_login)).assertIsDisplayed()
            assertLoginClosed()
        }
    }

    @Test fun homeChannelStripKeepsItsOffsetAcrossSearch() {
        val state = FeedState()
        val channels = com.hanestl.flule34.feed.hanimeChannels("en", "Following")
        ui.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    if (state.search) {
                        com.hanestl.flule34.feed.SearchHeader(state, Site.HANIME, state.searchFilters, state::back, {}, {}) {}
                    } else {
                        com.hanestl.flule34.feed.HomeHeader(state, Site.HANIME, channels) {}
                    }
                }
            }
        }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(channels.lastIndex)
        val last = ui.onNodeWithText(channels.last().title)
        last.assertIsDisplayed().performClick()
        val before = last.assertIsSelected().fetchSemanticsNode().boundsInRoot.left
        ui.onNodeWithContentDescription(app.getString(R.string.feed_search)).performClick()
        ui.onNode(hasSetTextAction()).assertIsFocused()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        val after = ui.onNodeWithText(channels.last().title).assertIsDisplayed().assertIsSelected().fetchSemanticsNode().boundsInRoot.left
        ui.runOnIdle { check(state.index == channels.lastIndex && kotlin.math.abs(after - before) < 3f) }
    }

    @Test fun ruleHomePlacesQuickFiltersBetweenChannelsAndCards() = offlineHome(Site.R34, 1)

    @Test fun hanimeHomePlacesTwoColumnsDirectlyBelowChannels() = offlineHome(Site.HANIME, 2)

    private fun offlineHome(site: Site, columns: Int) {
        val samples = List(8) { index ->
            Video(site, "sample-$index", "Sample ${index + 1}", "", duration = "2:10", views = "1200",
                rating = 92, ratingVotes = 50, publishedLabel = "2025-01-01")
        }
        val state = FeedState().apply { seeds = mapOf("offline" to samples) }
        var opened: Video? = null
        val activeTab = if (site == Site.R34) "rule34video" else "hanime"
        val destinations = mutableListOf<String>()
        val dark = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme(dark.value) {
                val channels = com.hanestl.flule34.feed.homeChannels(site)
                Column(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).fillMaxWidth()) {
                        com.hanestl.flule34.feed.HomeChannelPager(state, site, channels, openFilters = {}) { listing ->
                            val timeline = state.timeline(listing).apply { videos = samples; next = 2; more = false }
                            VideoTimeline(app, state, site, channels, listing,
                                timeline, { opened = it }, columns, hidden = false, preview = false, prefetch = false,
                                onVerify = { error("Unexpected verification") }, fetch = { error("Unexpected network load") })
                        }
                    }
                    HaruBottomBar(activeTab, tabs) { destinations.add(it) }
                }
            }
        }
        val search = ui.onNodeWithContentDescription(app.getString(R.string.feed_search)).assertIsDisplayed()
        search.assertHeightIsEqualTo(48.dp)
        val nav = hasTestTag("main-navigation")
        ui.onNode(nav).assertHeightIsEqualTo(68.dp)
        val active = ui.onNode(hasText(site.label) and hasAnyAncestor(nav)).assertIsSelected()
        val channel = ui.onNodeWithText(app.getString(R.string.feed_following)).assertIsDisplayed()
        val covers = ui.onAllNodesWithTag("feed-cover")
        val first = covers[0].assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        fun captureHome(name: String) {
            // Sample the empty inset between the cover and the title, before any navigation ripples.
            val image = captureRoot()
            val color = image.getPixel(first.center.x.toInt(), first.bottom.toInt() + 2)
            val expected = if (dark.value) 0xff242529.toInt() else 0xfff1f2f4.toInt()
            check(color == expected) { "$name card: ${color.toUInt().toString(16)}" }
            val args = InstrumentationRegistry.getArguments()
            if (args.getString("haruCaptureOffline") == "true") {
                checkIsolatedPackage()
                saveOfflineImage(name, image)
            }
        }
        val strip = channel.fetchSemanticsNode().boundsInRoot
        check(search.fetchSemanticsNode().boundsInRoot.bottom <= strip.top && strip.bottom <= first.top)
        val duration = ui.onNodeWithText(app.getString(R.string.feed_home_duration))
        if (site == Site.R34) {
            val quick = duration.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            check(strip.bottom <= quick.top && quick.bottom <= first.top)
            captureHome("r34-home")
            ui.runOnIdle { dark.value = true }
            search.assertHeightIsEqualTo(48.dp)
            ui.onNode(nav).assertHeightIsEqualTo(68.dp)
            captureHome("r34-home-dark")
            ui.runOnIdle { dark.value = false }
            channel.performClick()
            duration.assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.feed_latest)).performClick().assertIsSelected()
            // A pager can retain neighbouring pages. Only one duration filter may be visible.
            val durations = ui.onAllNodesWithText(app.getString(R.string.feed_home_duration))
            val visible = durations.fetchSemanticsNodes().indices.count { durations[it].isDisplayed() }
            check(visible == 1) { "Expected one visible duration filter, found $visible" }
        } else {
            duration.assertDoesNotExist()
            val second = covers[1].assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            check(first.top == second.top && first.right <= second.left)
            captureHome("hanime-home")
            ui.runOnIdle { dark.value = true }
            search.assertHeightIsEqualTo(48.dp)
            ui.onNode(nav).assertHeightIsEqualTo(68.dp)
            captureHome("hanime-home-dark")
            ui.runOnIdle { dark.value = false }
        }
        active.performClick()
        ui.onNode(hasText(app.getString(R.string.haru_profile)) and hasAnyAncestor(nav)).performClick()
        ui.runOnIdle { check(destinations == listOf("profile")) }
        covers[0].performClick()
        ui.runOnIdle { check(opened == samples.first() && state.index == 1) }
    }

    @Test fun ruleFilterSearchKeepsDraftAndSeparatesExcludedItems() {
        val initial = Filters().set("duration_from", "300").set("duration_to", "1200")
        var applied: Filters? = null
        var attempts = 0
        ui.setContent {
            MaterialTheme {
                com.hanestl.flule34.feed.FilterSheet(Site.R34, initial, {}, suggestions = { query, kind ->
                    // The device catalog can contain additional aliases. Only the primary
                    // query should fail on the first attempt and supply the selected row.
                    if (query != "No") {
                        check(attempts >= 2 && query.length >= 2 && kind in setOf("tag", "category"))
                        return@FilterSheet emptyList()
                    }
                    if (++attempts == 1) error("offline")
                    listOf(com.hanestl.flule34.network.DiscoveryItem("71", "North", "", kind, total = 24))
                }) { applied = it }
            }
        }
        fun action(id: Int, kind: Int) = ui.onNodeWithText(app.getString(id, app.getString(kind)))
        fun label(id: Int) = ui.onNodeWithText(app.getString(id))
        fun enter(kind: Int, exclude: Boolean = false) {
            action(if (exclude) R.string.feed_skip_kind else R.string.feed_add_kind, kind).performScrollTo().performClick()
            awaitNode(hasSetTextAction())
            ui.onNode(hasSetTextAction()).performTextInput("N")
            label(R.string.feed_minchars).assertIsDisplayed()
            ui.onNode(hasSetTextAction()).performTextInput("o")
        }
        fun select() {
            awaitNode(hasText("North") and hasClickAction() and hasText(app.getString(R.string.feed_result_total, 24)))
            ui.onNodeWithText(app.getString(R.string.feed_result_total, 24)).performClick()
            ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        }
        awaitNode(hasText(app.getString(R.string.feed_filter)))
        enter(R.string.feed_tag)
        awaitNode(hasText(app.getString(R.string.feed_retry)))
        label(R.string.feed_retry).performClick()
        select()
        enter(R.string.feed_tag)
        select()
        ui.onNodeWithText("North").performScrollTo().assertIsDisplayed()
        action(R.string.feed_add_kind, R.string.feed_model).performScrollTo().performClick()
        awaitNode(hasSetTextAction())
        ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        label(R.string.feed_exclude).performScrollTo().performClick()
        enter(R.string.feed_category, true)
        select()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_rating)).performScrollTo().performClick()
        ui.onNodeWithText("90%").performClick()
        label(R.string.feed_sort).performScrollTo()
        val apply = ui.onNodeWithText(app.getString(R.string.feed_apply_count, 4))
        apply.assertIsDisplayed()
        ui.runOnIdle { check(applied == null) }
        if (InstrumentationRegistry.getArguments().getString("haruCaptureFilter") == "true") {
            check(app.packageName.endsWith(".nativedebug"))
            check(android.os.Build.VERSION.SDK_INT >= 29)
            val bitmap = ui.runOnIdle {
                val activityRoot = ui.activity.window.decorView.rootView
                val sheet = android.view.inspector.WindowInspector.getGlobalWindowViews().single {
                    it !== activityRoot && it.isShown && it.hasWindowFocus() && it.context.packageName == app.packageName
                }
                android.graphics.Bitmap.createBitmap(sheet.width, sheet.height, android.graphics.Bitmap.Config.ARGB_8888)
                    .also { sheet.draw(android.graphics.Canvas(it)) }
            }
            File(app.getExternalFilesDir(null), "rule-review.png").outputStream().use { stream ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        apply.performClick()
        ui.runOnIdle {
            val filters = requireNotNull(applied)
            check(filters.count == 4 && filters.fields["minRating"] == "90")
            check(filters.params()["tag_ids"] == "all,71" && filters.params()["temp_skip_items"] == "cat:71")
        }
    }

    @Test fun hanimeFilterStagesResetRestoresMonthAndAppliesSiteKeys() {
        val initial = Filters().set("date", "2021 年 4 月").set("duration", "5 分鐘 +")
        val visible = androidx.compose.runtime.mutableStateOf(true)
        var applied: Filters? = null
        ui.setContent {
            MaterialTheme {
                if (visible.value) com.hanestl.flule34.feed.FilterSheet(Site.HANIME, initial, { visible.value = false }) {
                    applied = it
                    visible.value = false
                }
            }
        }
        fun control(id: Int) = ui.onNodeWithContentDescription(app.getString(id))
        fun label(id: Int) = ui.onNodeWithText(app.getString(id))
        fun choose(id: Int, value: String) {
            // The sheet can still be moving after a scroll on API 24. Activate the
            // displayed node itself, not its previous position in the window.
            val click = androidx.compose.ui.semantics.SemanticsActions.OnClick
            control(id).performScrollTo().assertIsDisplayed().performSemanticsAction(click) { check(it()) }
            awaitNode(isPopup())
            val option = hasText(value) and hasAnyAncestor(isPopup())
            awaitNode(option)
            ui.onNode(option).performScrollTo().assertIsDisplayed().performSemanticsAction(click) { check(it()) }
            ui.waitUntil(5000) { ui.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
            control(id).assertTextContains(value)
        }
        val title = app.getString(R.string.feed_han_filter)
        awaitNode(hasText(title))
        label(R.string.feed_clear_all).performClick()
        label(R.string.feed_apply_all).assertIsDisplayed()
        pressDialogBack(hasText(title))
        ui.waitUntil(5000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle { check(applied == null); visible.value = true }
        awaitNode(hasText(title))
        ui.onNodeWithText(app.getString(R.string.feed_month_format, 4)).assertExists()
        choose(R.string.feed_date, "过去1周")
        control(R.string.feed_month_label).assertDoesNotExist()
        choose(R.string.feed_date, app.getString(R.string.feed_month) + "…")
        ui.onNodeWithText(app.getString(R.string.feed_year_format, 2021)).assertExists()
        choose(R.string.feed_month_label, app.getString(R.string.feed_month_format, 6))
        choose(R.string.feed_sort, "最新上传")
        choose(R.string.feed_category, "2D动画")
        label(R.string.feed_category).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("5分钟以上").assertIsSelected()
        val apply = ui.onNodeWithText(app.getString(R.string.feed_apply_count, 4))
        apply.assertIsDisplayed()
        ui.runOnIdle { check(applied == null) }
        if (InstrumentationRegistry.getArguments().getString("haruCaptureFilter") == "true") {
            check(app.packageName.endsWith(".nativedebug"))
            check(android.os.Build.VERSION.SDK_INT >= 29)
            val bitmap = ui.runOnIdle {
                val activityRoot = ui.activity.window.decorView.rootView
                val sheet = android.view.inspector.WindowInspector.getGlobalWindowViews().single {
                    it !== activityRoot && it.isShown && it.hasWindowFocus() && it.context.packageName == app.packageName
                }
                android.graphics.Bitmap.createBitmap(sheet.width, sheet.height, android.graphics.Bitmap.Config.ARGB_8888)
                    .also { sheet.draw(android.graphics.Canvas(it)) }
            }
            File(app.getExternalFilesDir(null), "filter-review.png").outputStream().use { stream ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        apply.performClick()
        ui.runOnIdle {
            check(applied == initial.set("date", "2021 年 6 月").set("genre", "2D動畫").set("sort", "最新上傳"))
        }
    }

    @Test fun searchHistoryEditsDoNotReloadPopularTags() {
        val state = FeedState()
        val users = mutableListOf<String>()
        var submitted = ""
        var popularLoads = 0
        var deletes = 0
        var clears = 0
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.feed.SearchLanding(state, Site.R34, "offline", { submitted = it }, {},
                    loadHistory = { users.add(it); listOf("North", "West") },
                    delete = { text, owner -> users.add(owner); check(text == "North"); deletes++ },
                    clear = { users.add(it); clears++ },
                    popular = {
                        popularLoads++
                        (1..13).map { com.hanestl.flule34.network.DiscoveryItem("$it", "Sample $it", "/tags/$it/", "tag") }
                    })
            }
        }
        fun label(id: Int) = ui.onNodeWithText(app.getString(id))
        val clear = app.getString(R.string.feed_clear)
        awaitNode(hasText("North"))
        awaitNode(hasText("Sample 1"))
        ui.onNodeWithText("Sample 12").assertExists()
        ui.onNodeWithText("Sample 13").assertDoesNotExist()
        captureOfflineReview("search-landing")
        ui.onNodeWithText("West").performClick()
        ui.runOnIdle { check(submitted == "West" && users.size == 1) { "History click: submitted=$submitted, calls=${users.size}" } }
        ui.onAllNodesWithContentDescription(app.getString(R.string.feed_remove))[0].performClick()
        ui.onNodeWithText("North").assertDoesNotExist()
        ui.runOnIdle { check(deletes == 1 && submitted == "West") }
        ui.onNodeWithText(clear).performClick()
        label(R.string.feed_history_scope).assertIsDisplayed()
        label(R.string.feed_cancel).performClick()
        ui.runOnIdle { check(clears == 0) }
        ui.onNodeWithText(clear).performClick()
        ui.onNode(hasText(clear) and hasAnyAncestor(isDialog())).performClick()
        awaitNode(hasText(app.getString(R.string.feed_home_history_empty)))
        ui.runOnIdle { check(clears == 1 && popularLoads == 1 && users == List(3) { "offline" }) }
    }

    @Test fun signedOutSearchSkipsHistoryAndPopularRetryHasDistinctEmptyState() {
        var historyCalls = 0
        var attempts = 0
        val state = FeedState()
        ui.setContent {
            MaterialTheme {
                com.hanestl.flule34.feed.SearchLanding(state, Site.R34, null, {}, {},
                    loadHistory = { historyCalls++; listOf("Unexpected") }, delete = { _, _ -> error("Unexpected delete") },
                    clear = { error("Unexpected clear") }, popular = {
                        if (++attempts == 1) error("offline")
                        emptyList()
                    })
            }
        }
        awaitNode(hasText(app.getString(R.string.feed_popular_failed)))
        ui.onNodeWithText(app.getString(R.string.feed_home_history_login)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.feed_retry)).performClick()
        awaitNode(hasText(app.getString(R.string.feed_popular_empty)))
        ui.runOnIdle { check(historyCalls == 0 && attempts == 2) }
    }

    @Test fun alternateTagOpensExactCollectionAfterFocusClears() {
        val state = FeedState().apply { search = true; commitSearch("Previous"); scope = "video" }
        val timeline = state.searchTimeline.apply { next = 4 }
        val results = state.searchResults
        val hit = com.hanestl.flule34.network.DiscoveryItem("1", "North Star", "/tags/1/", "tag")
        val result = kotlinx.coroutines.CompletableDeferred<List<com.hanestl.flule34.network.DiscoveryItem>>()
        var requested = ""
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    val select = com.hanestl.flule34.feed.rememberLocalTagAction(state, Site.R34, { error("Unexpected search") }) {
                        requested = it
                        result.await()
                    }
                    com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.searchFilters, state::back, {}, {}) { draft ->
                        com.hanestl.flule34.feed.SearchAutocomplete(app, state, Site.R34, draft, {}, {}, {}, select,
                            local = { LocalSuggestions(tags = listOf(TagSuggestion("North_Star", "北极星", "北星"))) },
                            fetch = { emptyList() })
                    }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performClick().performTextReplacement("北")
        awaitNode(hasText("北极星 · North_Star"))
        ui.onNodeWithText(app.getString(R.string.feed_matched_alias, "北星")).assertIsDisplayed()
        captureOfflineReview("matched-tag")
        ui.onNodeWithText("北极星 · North_Star").performClick()
        field.assertIsNotFocused().assertTextContains("北")
        ui.runOnIdle {
            check(requested == "North_Star" && state.collection == null)
            check(state.input == "北" && state.query == "Previous")
        }
        result.complete(listOf(hit))
        ui.waitUntil(5000) { state.collection == hit }
        field.assertDoesNotExist()
        ui.runOnIdle {
            check(state.input == "Previous" && state.query == "Previous" && !state.typing)
            check(state.searchTimeline === timeline && timeline.next == 4)
        }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        field.assertIsNotFocused().assertTextContains("Previous")
        ui.runOnIdle {
            check(state.collection == null && state.search && state.scope == "video")
            check(state.searchResults === results && state.searchTimeline === timeline && timeline.next == 4)
        }
    }

    @Test fun lateLocalTagCannotReplaceResubmittedEditedOrClosedSearch() {
        val state = FeedState().apply { search = true; commitSearch("North") }
        val hit = com.hanestl.flule34.network.DiscoveryItem("1", "North Star", "/tags/1/", "tag")
        val requests = List(3) { kotlinx.coroutines.CompletableDeferred<List<com.hanestl.flule34.network.DiscoveryItem>>() }
        var calls = 0
        var submissions = 0
        ui.setContent {
            MaterialTheme {
                val select = com.hanestl.flule34.feed.rememberLocalTagAction(state, Site.R34, { submissions++ }) {
                    requests[calls++].await()
                }
                androidx.compose.material3.TextButton(onClick = { select("North_Star") }) { Text("Select") }
            }
        }
        fun start(index: Int) {
            ui.onNodeWithText("Select").performClick()
            ui.runOnIdle { check(calls == index + 1) }
        }
        start(0)
        ui.runOnIdle {
            state.commitSearch("North")
            requests[0].complete(listOf(hit))
        }
        ui.runOnIdle { check(state.collection == null && state.query == "North") }
        start(1)
        ui.runOnIdle {
            state.input = "Other"
            state.typing = true
            requests[1].complete(emptyList())
        }
        ui.runOnIdle { check(submissions == 0 && state.input == "Other" && state.typing) }
        start(2)
        ui.runOnIdle {
            state.back()
            requests[2].complete(listOf(hit))
        }
        ui.runOnIdle { check(!state.search && state.collection == null && submissions == 0) }
    }

    @Test fun localTitleOpensDetailWithoutSubmittingOrLosingSearchDraft() {
        val state = FeedState().apply { search = true; commitSearch("Previous") }
        val timeline = state.searchTimeline.apply { next = 4 }
        val detail = androidx.compose.runtime.mutableStateOf(false)
        val sample = Video(Site.R34, "42", "Original", "${Site.R34.base}/video/42/sample/")
        var opened: Video? = null
        var requests = 0
        ui.setContent {
            OfflineReviewTheme {
                if (detail.value) return@OfflineReviewTheme
                Column(Modifier.fillMaxSize()) {
                    com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.searchFilters, state::back, {}, {}) { draft ->
                        com.hanestl.flule34.feed.SearchAutocomplete(app, state, Site.R34, draft,
                            { error("Unexpected search") }, {}, { opened = it; detail.value = true }, {},
                            local = { LocalSuggestions(titles = listOf(TitleSuggestion(sample, "Northern sky"))) },
                            fetch = { requests++; emptyList() })
                    }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performClick().performTextReplacement("N")
        awaitNode(hasText("Northern sky"))
        ui.onNodeWithText(app.getString(R.string.feed_learned_title, sample.title)).assertIsDisplayed()
        captureOfflineReview("learned-title")
        ui.onNodeWithText("Northern sky").performClick()
        field.assertDoesNotExist()
        ui.onNodeWithText("Northern sky").assertDoesNotExist()
        ui.runOnIdle {
            check(opened == sample && requests == 0 && !state.typing)
            check(state.input == "N" && state.query == "Previous")
            detail.value = false
        }
        field.assertIsNotFocused().assertTextContains("Previous")
        ui.runOnIdle {
            check(state.searchTimeline === timeline && timeline.next == 4 && requests == 0)
        }
    }

    @Test fun overviewKeepsFullGroupsAndRestoresPositionAfterOpeningACollection() {
        val state = FeedState().apply { search = true; commitSearch("Sample") }
        val requests = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    if (state.collection == null) {
                        com.hanestl.flule34.feed.SearchSuggestions(state, {}) { query, kind ->
                            check(query == "Sample")
                            requests.add(kind)
                            if (kind == "category") emptyList() else (1..24).map {
                                com.hanestl.flule34.network.DiscoveryItem("$it", "$kind sample $it", "/$kind/$it/", kind, total = it * 1000)
                            }
                        }
                    } else Text("Opened")
                }
            }
        }
        awaitNode(hasText("tag sample 1 · 1K"))
        ui.runOnIdle {
            check(requests.sorted() == listOf("category", "model", "tag"))
            state.scope = "tag"
        }
        awaitNode(hasText("tag sample 1"))
        ui.onNodeWithText(app.getString(R.string.feed_scope_total, "1K")).assertIsDisplayed()
        captureOfflineReview("search-group")
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        ui.onNodeWithText("tag sample 13").assertIsDisplayed().performClick()
        awaitNode(hasText("Opened"))
        ui.runOnIdle { check(state.collection?.id == "13"); state.back() }
        ui.onNodeWithText("tag sample 13").assertIsDisplayed()
        ui.runOnIdle { check(requests.size == 3); state.scope = "category" }
        ui.onNodeWithText(app.getString(R.string.feed_scope_empty, app.getString(R.string.feed_category))).assertIsDisplayed()
        ui.runOnIdle {
            state.applySearchFilters(Filters().set("flag1", "2109"))
            state.commitSearch("")
            state.scope = "tag"
        }
        awaitNode(hasText(app.getString(R.string.feed_scope_empty, app.getString(R.string.feed_tag))))
        ui.runOnIdle { check(requests.size == 3) }
    }

    @Test fun searchDraftKeepsResultsUntilSubmitAndGroupsSuggestions() {
        val state = FeedState().apply { search = true; commitSearch("Sample") }
        val fetches = mutableListOf<String>()
        val suggestion = com.hanestl.flule34.network.DiscoveryItem("1", "North", "/tags/1/", "tag", total = 72)
        ui.setContent {
            MaterialTheme {
                val focus = androidx.compose.ui.platform.LocalFocusManager.current
                Column(Modifier.fillMaxSize()) {
                    com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.searchFilters, state::back,
                        { state.applySearchFilters(Filters().set("flag1", "2109")) },
                        { if (state.commitSearch(it)) focus.clearFocus() }) { draft ->
                        com.hanestl.flule34.feed.SearchAutocomplete(app, state, Site.R34, draft, {}, {}, {}, {},
                            local = { LocalSuggestions(tags = if (it == "北") listOf(TagSuggestion("North", "北方")) else emptyList()) },
                            fetch = {
                                fetches.add(it)
                                listOf(suggestion, suggestion.copy(kind = "model", title = "Noah"),
                                    suggestion.copy(kind = "category", title = "Notebook"))
                            })
                    }
                    com.hanestl.flule34.feed.SearchScopes(state, Site.R34)
                    if (state.hasResults) Text("Results: ${state.query}")
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performClick().performTextReplacement("北")
        awaitNode(hasText("北方 · North"))
        ui.runOnIdle { check(fetches.isEmpty()) }
        field.performTextReplacement("N")
        ui.onNodeWithText("北方 · North").assertDoesNotExist()
        field.performTextReplacement("No")
        awaitNode(hasText("North · 72"))
        ui.onNodeWithText("Notebook · 72").assertIsDisplayed()
        ui.onNodeWithText("Noah · 72").assertIsDisplayed()
        ui.onNodeWithText("Results: Sample").assertIsDisplayed()
        ui.runOnIdle { check(fetches == listOf("No")) }
        if (InstrumentationRegistry.getArguments().getString("haruCaptureSearch") == "true") {
            check(app.packageName.endsWith(".nativedebug"))
            val image = captureRoot()
            File(app.getExternalFilesDir(null), "search-review.png").outputStream().use { stream ->
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).performClick()
        ui.onNodeWithText("North · 72").assertDoesNotExist()
        ui.runOnIdle { check(state.input == "No" && state.query == "Sample" && state.searchFilters.count == 1) }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_clear)).performClick()
        field.assertIsFocused()
        ui.onNodeWithText("Results: Sample").assertIsDisplayed()
        field.performTextReplacement(" New ")
        field.performImeAction()
        ui.onNodeWithText("Results: New").assertIsDisplayed()
        field.assertIsNotFocused()
    }

    @Test fun emptySearchRequiresFiltersAndNeverCommitsDraftByAccident() {
        val state = FeedState().apply { search = true; typing = true; input = "draft" }
        check(!state.commitSearch(" ") && state.input == "draft" && !state.hasResults)
        state.applySearchFilters(Filters().set("flag1", "2109"))
        check(state.hasResults && state.query.isEmpty() && state.input == "draft")
        state.changeSearchSite(Site.HANIME)
        check(!state.hasResults && state.input == "draft" && state.query.isEmpty())
        check(state.commitSearch("first"))
        state.input = "second"
        state.typing = true
        state.changeSearchSite(Site.R34)
        check(state.query == "first" && state.input == "second")
        check(!state.commitSearch(" ") && state.query == "first")
        state.applySearchFilters(Filters().set("flag1", "2109"))
        check(state.commitSearch("") && state.hasResults)
        state.applySearchFilters(Filters())
        check(!state.hasResults && state.typing)
    }

    @Test fun hanimeDirectoryRestoresFilteredScrollAfterSearch() {
        val state = FeedState().apply { discovery = true; directoryText = "a" }
        ui.setContent {
            OfflineReviewTheme {
                val back = rememberFeedBack(state)
                Column(Modifier.fillMaxSize()) {
                    com.hanestl.flule34.feed.SearchHeader(state, Site.HANIME, state.searchFilters, back, {}, {}) {}
                    if (state.discovery) {
                        androidx.compose.foundation.layout.Box(Modifier.height(180.dp)) {
                            com.hanestl.flule34.feed.Directory(app, state, Site.HANIME) { error("Unexpected network") }
                        }
                    } else Text("Offline results")
                }
            }
        }
        ui.runOnIdle { state.hanDirectoryScroll.requestScrollToItem(3, 8) }
        fun position() = ui.runOnIdle {
            state.hanDirectoryScroll.firstVisibleItemIndex to state.hanDirectoryScroll.firstVisibleItemScrollOffset
        }
        val before = position()
        check(before.first > 0)
        ui.runOnIdle { state.openDirectorySearch("genre", "Sample") }
        ui.onNodeWithText("Offline results").assertIsDisplayed()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("a")
        check(position() == before)
        ui.onNode(hasSetTextAction()).performTextReplacement("an")
        check(position() == (0 to 0))
    }

    @Test fun offlineDirectoryRefreshRetriesFirstPageAndContinuesPaging() {
        val state = FeedState(disk = null)
        val requests = mutableListOf<Int>()
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.feed.DirectoryResults(app, state, "model", "", {}) { kind, _, page ->
                    requests += page
                    if (requests.size == 3) throw java.io.IOException("Offline")
                    if (page > 1) emptyList() else {
                        val name = if (requests.size == 1) "Before refresh" else "After refresh"
                        listOf(com.hanestl.flule34.network.DiscoveryItem("1", name, "/sample/", kind))
                    }
                }
            }
        }
        val end = hasText(app.getString(R.string.feed_end))
        awaitNode(end)
        ui.onNodeWithText("Before refresh").assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown(startY = height * 0.25f, endY = height * 0.95f) }
        val retry = hasText(app.getString(R.string.feed_retry))
        awaitNode(retry)
        ui.onNodeWithText("Before refresh").assertIsDisplayed()
        ui.onNode(retry).performClick()
        awaitNode(end)
        ui.onNodeWithText("Before refresh").assertDoesNotExist()
        ui.onNodeWithText("After refresh").assertIsDisplayed()
        ui.runOnIdle { check(requests == listOf(1, 2, 1, 1, 2)) }
    }

    @Test fun offlineChannelFilterAndRetryReuseOneDirectory() {
        val state = FeedState(disk = null)
        val term = androidx.compose.runtime.mutableStateOf("")
        var reads = 0
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.feed.DirectoryResults(app, state, "channel", term.value, {}) { kind, query, page ->
                    check(kind == "channel" && query.isEmpty() && page == 1)
                    reads++
                    if (reads == 1) throw java.io.IOException("Offline")
                    listOf("North", "West").map { com.hanestl.flule34.network.DiscoveryItem(it, it, "/$it/", kind) }
                }
            }
        }
        val retry = hasText(app.getString(R.string.feed_retry))
        awaitNode(retry)
        ui.onNode(retry).performClick()
        awaitNode(hasText("North"))
        ui.runOnIdle { term.value = " eS " }
        ui.onNodeWithText("North").assertDoesNotExist()
        ui.onNodeWithText("West").assertIsDisplayed()
        ui.runOnIdle { term.value = "missing" }
        ui.onNodeWithText(app.getString(R.string.feed_directory_no_loaded)).assertIsDisplayed()
        captureOfflineReview("discovery-channel-empty")
        ui.runOnIdle { term.value = "" }
        ui.onNodeWithText("North").assertIsDisplayed()
        ui.runOnIdle { check(reads == 2) }
    }

    @Test fun directoryTranslationLongPressUsesTheWholeRowWithoutOpeningTheCollection() {
        val rows = listOf("tag", "category", "model", "channel").map { kind ->
            com.hanestl.flule34.network.DiscoveryItem(kind, "Offline $kind 163", "/$kind/", kind)
        }
        val opened = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    rows.forEach { item ->
                        com.hanestl.flule34.feed.DirectoryItem(item, true) { opened += item.kind }
                    }
                }
            }
        }
        val editor = hasText(app.getString(R.string.translate_edit))
        val editable = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        ui.onAllNodes(editable).assertCountEquals(2)
        val targets = listOf(
            ui.onAllNodesWithTag("site-avatar-fallback", useUnmergedTree = true)[0],
            ui.onNodeWithText(app.getString(R.string.feed_category), useUnmergedTree = true),
        )
        targets.forEachIndexed { index, target ->
            target.performTouchInput { longClick(durationMillis = 1100) }
            awaitNode(editor)
            ui.onNode(editor).assertIsDisplayed()
            ui.runOnIdle { check(opened.size == index) }
            ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
            ui.onNode(editor).assertDoesNotExist()
            ui.onNodeWithText(rows[index].title, useUnmergedTree = true).performTouchInput { click() }
            ui.runOnIdle { check(opened == rows.take(index + 1).map { it.kind }) }
        }
    }

    @Test fun discoveryCardsShowCountsAndOpenTheMatchingCollectionTitle() {
        val rows = listOf("tag", "category", "model", "channel").mapIndexed { i, kind ->
            com.hanestl.flule34.network.DiscoveryItem("$i", "Offline $kind", "/$kind/$i/", kind,
                thumbnail = "data:image/png;base64,AA==", total = if (i == 2) 12 else 0)
        }
        val selected = androidx.compose.runtime.mutableStateOf<com.hanestl.flule34.network.DiscoveryItem?>(null)
        val hidden = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize().padding(12.dp)) {
                    val item = selected.value
                    if (item == null) rows.forEach { row ->
                        com.hanestl.flule34.feed.DirectoryItem(row, hidden.value) { selected.value = row }
                    } else {
                        com.hanestl.flule34.feed.CollectionTitle(item, Site.R34, hidden.value)
                        androidx.compose.material3.TextButton(onClick = { selected.value = null }) { Text("Back") }
                    }
                }
            }
        }
        val avatars = ui.onAllNodesWithTag("site-avatar-fallback", useUnmergedTree = true)
        avatars.assertCountEquals(4)
        avatars[2].assertWidthIsEqualTo(40.dp).assertHeightIsEqualTo(40.dp)
        ui.onNodeWithText(app.resources.getQuantityString(R.plurals.rule_directory_videos, 12, 12)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.feed_category)).assertIsDisplayed()
        captureOfflineReview("discovery-directory")
        ui.onNodeWithText(rows[2].title).performClick()
        ui.runOnIdle { check(selected.value == rows[2]) }
        avatars.assertCountEquals(0)
        ui.runOnIdle { hidden.value = false }
        ui.waitUntil(5000) { avatars.fetchSemanticsNodes().size == 1 }
        avatars[0].assertWidthIsEqualTo(34.dp).assertHeightIsEqualTo(34.dp)
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText(rows[3].title).assertIsDisplayed()
    }

    @Test fun discoverySearchHintTracksLocalAndRemoteDirectories() {
        val state = FeedState().apply { discovery = true }
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.searchFilters, state::back, {}, {}) {}
                    com.hanestl.flule34.feed.DirectoryTabs(state)
                }
            }
        }
        for (kind in listOf(R.string.feed_tag, R.string.feed_category, R.string.feed_model, R.string.feed_channel)) {
            val label = app.getString(kind)
            ui.onNodeWithText(label).performClick()
            val hint = if (kind == R.string.feed_channel) R.string.feed_directory_filter_loaded else R.string.feed_directory_search_all
            ui.onNodeWithText(app.getString(hint, label), useUnmergedTree = true).assertIsDisplayed()
            ui.onNode(hasSetTextAction()).assertHeightIsEqualTo(48.dp)
        }
        captureOfflineReview("discovery-channel-filter")
        ui.onNode(hasSetTextAction()).performTextInput("North")
        ui.runOnIdle { check(state.directoryText == "North" && state.artistText.isEmpty()) }
        ui.onNodeWithText(app.getString(R.string.feed_channel)).performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("North")
        ui.onNodeWithText(app.getString(R.string.feed_model)).performClick()
        ui.onNode(hasSetTextAction()).assertIsNotFocused()
        ui.onNodeWithText("North").assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.feed_directory_search_all, app.getString(R.string.feed_model)),
            useUnmergedTree = true).assertIsDisplayed()
        ui.runOnIdle { check(state.directory == "model" && state.directoryText.isEmpty()) }
    }

    @Test fun collectionConditionCanBeRemovedWithoutLeavingThePage() {
        val state = FeedState().apply {
            open(com.hanestl.flule34.network.DiscoveryItem("7", "Offline category", "/categories/sample/", "category"))
        }
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.collectionFilters, state::back, {}, {}) {}
                    com.hanestl.flule34.feed.CollectionConditions(state)
                }
            }
        }
        val clear = app.getString(R.string.feed_collection_clear)
        ui.onNodeWithText("2").assertIsDisplayed()
        ui.onNodeWithText(clear).assertIsDisplayed()
        captureOfflineReview("collection-conditions")
        val label = ui.onNode(hasText("Offline category") and hasAnyAncestor(hasScrollToIndexAction()), useUnmergedTree = true)
        label.performTouchInput { click() }
        ui.runOnIdle { check(state.collectionFilters.entities.single().id == "7") }
        label.performTouchInput { longClick(durationMillis = 1100) }
        awaitNode(hasText(app.getString(R.string.translate_edit)) and hasAnyAncestor(isDialog()))
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.runOnIdle { check(state.collectionFilters.entities.single().id == "7") }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_remove)).performTouchInput { click() }
        ui.onNodeWithText(clear).assertDoesNotExist()
        ui.onNodeWithText("2").assertDoesNotExist()
        ui.onNodeWithText("Offline category").assertIsDisplayed()
        ui.runOnIdle { state.collectionFilters = Filters().set("minRating", "80").set("sort_by", "rating") }
        ui.onNodeWithText(app.getString(R.string.feed_collection_rating, "80")).assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle { check(state.collectionFilters.fields["minRating"] == "80") }
        ui.onNodeWithText(clear).performClick()
        ui.runOnIdle { check(state.collectionListing(Site.R34).params() == mapOf("sort_by" to "post_date")) }
    }

    @Test fun channelCollectionOffersOnlySortingAndReturnsToDirectory() {
        val item = com.hanestl.flule34.network.DiscoveryItem("7", "Sample channel", "/channels/sample/", "channel")
        val state = FeedState().apply { discovery = true; directory = "channel"; directoryText = "North"; open(item) }
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.collectionFilters, rememberFeedBack(state),
                        { error("Channel should not show advanced filters") }, {}) {}
                }
            }
        }
        ui.onNodeWithContentDescription(app.getString(R.string.feed_filter)).assertDoesNotExist()
        val sort = ui.onNodeWithContentDescription(app.getString(R.string.feed_sort))
        sort.performClick()
        ui.onNodeWithText(app.getString(R.string.feed_relevance)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.feed_latest)).assertIsSelected()
        for (label in listOf(R.string.feed_views, R.string.feed_highest_rated, R.string.feed_long, R.string.feed_random)) {
            ui.onNodeWithText(app.getString(label)).assertIsDisplayed()
        }
        val rated = ui.onNodeWithText(app.getString(R.string.feed_highest_rated))
        rated.performClick()
        ui.runOnIdle { check(state.collection == item && state.collectionFilters.fields == mapOf("sort_by" to "rating")) }
        sort.performClick()
        rated.assertIsSelected().performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("North")
        ui.runOnIdle { check(state.discovery && state.collection == null && state.directory == "channel") }
    }

    @Test fun rankingsPreserveDiscoveryAndOpenSortedCollections() {
        val state = FeedState().apply { discovery = true; directory = "channel"; directoryText = "Sample" }
        val previous = state.directoryCache.get("channel", "Sample", 0)
        ui.setContent {
            OfflineReviewTheme {
                val back = rememberFeedBack(state)
                Column(Modifier.fillMaxSize()) {
                    if (state.collection == null && state.ranking == com.hanestl.flule34.feed.RankingRoute.Menu) {
                        com.hanestl.flule34.feed.RankingsPage(state, back)
                    } else {
                        com.hanestl.flule34.feed.SearchHeader(state, Site.R34, state.collectionFilters, back, {}, {}) {}
                        if (state.ranking == null) com.hanestl.flule34.feed.DirectoryTabs(state)
                    }
                }
            }
        }
        ui.onNodeWithText(app.getString(R.string.feed_rankings)).performClick()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.feed_rank_artist_hint)).assertIsDisplayed()
        captureOfflineReview("rankings")
        val choices = listOf(
            Triple(R.string.feed_rank_popular, "/most-popular/", "video_viewed"),
            Triple(R.string.feed_rank_rated, "/top-rated/", "rating"),
        )
        for ((title, path, sort) in choices) {
            ui.onNodeWithText(app.getString(title)).performClick()
            ui.runOnIdle {
                val item = requireNotNull(state.collection)
                check(item.title == app.getString(title) && item.kind == "tag")
                val listing = Listing(Site.R34, null, "", state.collectionFilters, item.path)
                check(listing.params() == mapOf("path" to path, "sort_by" to sort))
            }
            ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        }
        ui.onNodeWithText(app.getString(R.string.feed_ranking)).performClick()
        ui.onNodeWithText(app.getString(R.string.feed_directory_search_all, app.getString(R.string.feed_ranking)),
            useUnmergedTree = true).assertIsDisplayed()
        captureOfflineReview("discovery-artist-search")
        ui.onNode(hasSetTextAction()).performTextInput("North")
        ui.runOnIdle {
            check(state.artistText == "North" && state.directoryText == "Sample")
            check(state.artistCache.get("rank", "North", 0) !== previous)
            state.open(com.hanestl.flule34.network.DiscoveryItem("1", "Offline artist", "/artist/1/", "model"))
        }
        ui.onNodeWithText("Offline artist").assertIsDisplayed()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("North")
        ui.onNodeWithContentDescription(app.getString(R.string.feed_back)).performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
        ui.onNodeWithText("Sample").assertIsDisplayed()
        ui.runOnIdle {
            check(state.discovery && state.directory == "channel" && state.artistText.isEmpty())
            check(state.directoryCache.get("channel", "Sample", 0) === previous)
        }
    }

    @Test fun backFromEditedSearchRestoresResultsWithoutReopeningSuggestions() {
        val state = FeedState()
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        ui.setContent {
            OfflineReviewTheme {
                val back = rememberFeedBack(state)
                if (state.search) Column {
                    com.hanestl.flule34.feed.SearchHeader(state, site.value, state.searchFilters, back,
                        openFilters = { error("Unexpected filter") }, submit = { error("Unexpected search") },
                    ) { draft -> Text("suggestion:$draft") }
                } else Text("Offline home")
            }
        }
        val field = ui.onNode(hasSetTextAction())
        val back = ui.onNodeWithContentDescription(app.getString(R.string.feed_back))
        for (target in Site.entries) {
            ui.runOnIdle {
                site.value = target
                state.search = true
                check(state.commitSearch("Original"))
                state.scope = "video"
            }
            val results = ui.runOnIdle { state.searchResults }
            ui.onNodeWithContentDescription(app.getString(R.string.feed_clear)).performClick()
            field.assertIsFocused().performTextInput("Draft")
            ui.onNodeWithText("suggestion:Draft").assertIsDisplayed()
            back.performClick()
            field.assertIsNotFocused().assertTextContains("Original")
            ui.onNodeWithText("suggestion:Original").assertDoesNotExist()
            ui.onNodeWithText("suggestion:Draft").assertDoesNotExist()
            ui.runOnIdle {
                check(state.search && !state.typing && state.query == "Original")
                check(state.searchResults === results && state.scope == "video")
            }
            back.performClick()
            ui.onNodeWithText("Offline home").assertIsDisplayed()
            ui.runOnIdle { check(!state.search && state.input.isEmpty() && state.query.isEmpty()) }
        }
    }

    @Test fun switchingSearchSiteKeepsTextButSeparatesFiltersAndTimelines() {
        val state = FeedState().apply {
            search = true
            input = "offline"
            query = input
            scope = "tag"
            searchFilters = Filters().set("flag1", "2109")
            index = 3
        }
        val results = state.searchTimeline
        ui.setContent { MaterialTheme { SearchSites(state, state.searchSite ?: Site.R34) } }
        ui.onNodeWithText(Site.HANIME.label).performClick()
        ui.runOnIdle {
            check(state.searchSite == Site.HANIME && state.input == "offline" && state.query == state.input)
            check(!state.typing && state.scope.isEmpty() && state.searchFilters == Filters())
            check(state.searchTimeline !== results)
            state.input = "new draft"
            state.typing = true
        }
        ui.onNodeWithText(Site.R34.label).performClick()
        ui.runOnIdle {
            check(state.searchSite == Site.R34 && state.typing && state.input == "new draft")
            check(state.searchTimeline !== results && state.searchTimeline.next == 1)
            state.back()
            state.back()
            check(!state.search && state.searchSite == null && state.index == 3)
        }
    }

    @Test fun hanimeFirstLaunchSwitchesBothHomesAndRestoresBarAfterSearch() {
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val original = app.prefs.getString("navigationOrder", null)
        val states = Site.entries.associateWith { FeedState() }
        val profile = hasText(app.getString(R.string.haru_profile)) and hasClickAction()
        try {
            app.prefs.edit().putString("navigationOrder", "hanime,rule34video,library,profile").apply()
            ui.setContent {
                HaruRoot { site, _ ->
                    val state = states.getValue(site)
                    val back = rememberFeedBack(state)
                    if (state.search) androidx.compose.material3.TextButton(onClick = back) { Text("close-search") }
                    else androidx.compose.material3.TextButton(onClick = { state.search = true }) { Text("home:${site.name}") }
                }
            }
            awaitNode(hasText("home:HANIME"))
            for (site in listOf(Site.HANIME, Site.R34, Site.HANIME)) {
                ui.onNodeWithText(site.label).performClick()
                val home = hasText("home:${site.name}")
                awaitNode(home)
                ui.onNodeWithText(site.label).assertIsSelected()
                ui.onNode(home).performClick()
                awaitNode(hasText("close-search"))
                ui.onNode(profile).assertDoesNotExist()
                if (site == Site.R34) {
                    ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                } else ui.onNodeWithText("close-search").performClick()
                awaitNode(profile)
                ui.onNode(home).assertIsDisplayed()
                ui.onNodeWithText(site.label).assertIsSelected()
            }
        } finally {
            app.prefs.edit().putString("navigationOrder", original).apply()
        }
    }

    @Test fun orderChangesDuringAndAfterRegistrationKeepActiveLibraryAndSite() {
        check(app.packageName.endsWith(".nativedebug"))
        val prefs = app.getSharedPreferences("test_order_observation", android.content.Context.MODE_PRIVATE)
        fun reorder(nav: String, library: String) {
            prefs.edit().putString("navigationOrder", nav).putString("libraryOrder", library).apply()
        }
        reorder("rule34video,hanime,library,profile", "hanime,rule34video,local")
        ui.setContent {
            // Apply a change after the first read but before the observer effect runs.
            androidx.compose.runtime.DisposableEffect(Unit) {
                reorder("library,profile,hanime,rule34video", "rule34video,local,hanime")
                onDispose {}
            }
            val values = rememberPreferenceValues(prefs)
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                        com.hanestl.flule34.account.LibraryScopes(values, {}, {},
                            account = { Text("offline:${it.name}") }) { _, _ -> Text("Offline library") }
                    }
                    HaruBottomBar("library", ordered(tabs, values["navigationOrder"] as? String)) {}
                }
            }
        }
        val nav = hasAnyAncestor(hasTestTag("main-navigation"))
        val library = ui.onNode(hasText(app.getString(R.string.haru_library)) and nav)
        val home = ui.onNode(hasText(Site.R34.label) and nav)
        val hanime = ui.onNode(hasText(Site.HANIME.label) and !nav)
        val r34 = ui.onNode(hasText(Site.R34.label) and !nav)
        fun left(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().left
        ui.waitForIdle()
        check(left(library.assertIsSelected()) < left(home))
        check(left(r34) < left(hanime.assertIsSelected()))
        ui.onNodeWithText("offline:HANIME").assertIsDisplayed()
        r34.performClick().assertIsSelected()
        ui.runOnIdle { reorder("profile,rule34video,hanime,library", "hanime,local,rule34video") }
        check(left(home) < left(library.assertIsSelected()))
        check(left(hanime) < left(r34.assertIsSelected()))
        ui.onNodeWithText("offline:R34").assertIsDisplayed()
        captureOfflineReview("library-reordered")
    }

    @Test fun displayOrderCancelsWithoutSavingAndKeepsOvershootAtTheLastRow() {
        val order = androidx.compose.runtime.mutableStateOf(tabs)
        val writes = mutableListOf<List<String>>()
        ui.setContent {
            OfflineReviewTheme {
                Column {
                    SettingsOrderEditor("navigationOrder", order.value) { writes.add(it); order.value = it }
                }
            }
        }
        val handle = ui.onNodeWithTag("order-navigationOrder-rule34video", useUnmergedTree = true)
        val start = handle.getUnclippedBoundsInRoot().top
        handle.performTouchInput {
            down(center)
            moveTo(center.copy(y = center.y + height * 2f))
            cancel()
        }
        ui.runOnIdle { check(order.value == tabs && writes.isEmpty()) }
        check(handle.getUnclippedBoundsInRoot().top == start)
        handle.performTouchInput {
            down(center)
            moveTo(center.copy(y = center.y + height * 5f))
            moveTo(center.copy(y = center.y + height * 4f))
            up()
        }
        ui.runOnIdle { check(writes == listOf(tabs.drop(1) + tabs.first())) }
    }

    @Test fun displayOrderHandlesMoveBothDirectionsWithoutChangingOtherList() {
        val nav = androidx.compose.runtime.mutableStateOf(tabs)
        val scope = androidx.compose.runtime.mutableStateOf(scopes)
        ui.setContent {
            MaterialTheme {
                Column {
                    SettingsOrderEditor("navigationOrder", nav.value) { nav.value = it }
                    SettingsOrderEditor("libraryOrder", scope.value) { scope.value = it }
                }
            }
        }
        fun drag(id: String, direction: Int) {
            ui.onNodeWithTag(id, useUnmergedTree = true).performTouchInput {
                swipe(center, center.copy(y = center.y + direction * height * 1.25f), durationMillis = 350)
            }
        }
        drag("order-navigationOrder-rule34video", 1)
        ui.runOnIdle { check(nav.value == listOf("hanime", "rule34video", "library", "profile") && scope.value == scopes) }
        drag("order-navigationOrder-rule34video", -1)
        drag("order-libraryOrder-rule34video", -1)
        ui.runOnIdle { check(nav.value == tabs && scope.value == listOf("rule34video", "local", "hanime")) }
    }

    @Test fun profileFirstLaunchDoesNotComposeSiteFeed() {
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val original = app.prefs.getString("navigationOrder", null)
        val site = app.prefs.getString("site", null)
        var openedFeed = false
        try {
            app.prefs.edit().putString("navigationOrder", "profile,library,hanime,rule34video").apply()
            ui.setContent { HaruRoot { _, _ -> androidx.compose.runtime.SideEffect { openedFeed = true } } }
            val profile = hasText(app.getString(R.string.haru_profile)) and hasClickAction()
            awaitNode(profile)
            ui.onNode(profile).assertIsSelected()
            ui.runOnIdle {
                check(!openedFeed)
                check(app.prefs.getString("site", null) == site)
            }
        } finally {
            app.prefs.edit().putString("navigationOrder", original).apply()
        }
    }

    @Test fun durationDialogBlocksInvertedRangeAndAcceptsSingleBound() {
        var saved: DurationBounds? = null
        ui.setContent { MaterialTheme { DurationDialog(DurationBounds(120, 60), {}) { saved = it } } }
        val apply = ui.onNodeWithText(app.getString(R.string.feed_apply))
        apply.assertIsNotEnabled()
        ui.onAllNodes(hasSetTextAction())[1].performTextClearance()
        apply.assertIsEnabled().performClick()
        ui.runOnIdle { check(saved == DurationBounds(120, null)) }
    }

    @Test fun permissionCallbackOnlyContinuesThePendingActionOnce() {
        var launches = 0
        var pendingCode = 0
        var calls = 0
        var prompted = false
        var step = PermissionStep.NOTIFICATIONS
        val notification = "android.permission.POST_NOTIFICATIONS"
        val storage = "android.permission.WRITE_EXTERNAL_STORAGE"
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                         input: I, options: ActivityOptionsCompat?) {
                check((input as Array<*>).single() == if (step == PermissionStep.NOTIFICATIONS) notification else storage)
                pendingCode = requestCode
                launches++
            }
        }
        fun deliver(permission: String, vararg results: Int) {
            val data = Intent()
                .putExtra(RequestMultiplePermissions.EXTRA_PERMISSIONS, arrayOf(permission))
                .putExtra(RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS, results)
            check(registry.dispatchResult(pendingCode, Activity.RESULT_OK, data))
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        lateinit var gate: (() -> Unit) -> Unit
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MaterialTheme {
                    gate = rememberPermissionGate(true, { prompted = true }) {
                        when {
                            step == PermissionStep.STORAGE -> PermissionRequest(step, storage)
                            prompted -> null
                            else -> PermissionRequest(step, notification)
                        }
                    }
                }
            }
        }
        ui.runOnIdle {
            gate { calls++ }
            gate { error("second tap replaced pending action") }
            check(launches == 1 && calls == 0)
            check(registry.dispatchResult(pendingCode, Activity.RESULT_CANCELED, null))
            check(calls == 1 && !prompted)
            gate { calls++ }
            deliver(notification)
            check(calls == 2 && !prompted)
        }
        ui.onNodeWithText(app.getString(R.string.downloads_permission)).assertDoesNotExist()
        ui.runOnIdle {
            gate { calls++ }
            deliver(notification, PackageManager.PERMISSION_DENIED)
            check(calls == 3 && prompted)
        }
        ui.onNodeWithText(app.getString(R.string.downloads_permission)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.runOnIdle {
            gate { calls++ }
            check(calls == 4 && launches == 3)
            prompted = false
            gate { calls++ }
            deliver(notification, PackageManager.PERMISSION_GRANTED)
            check(calls == 5 && prompted && launches == 4)
            step = PermissionStep.STORAGE
            gate { calls++ }
            deliver(storage)
            check(calls == 5 && launches == 5)
            gate { calls++ }
            deliver(storage, PackageManager.PERMISSION_DENIED)
            check(calls == 5 && launches == 6)
        }
        ui.onNodeWithText(app.getString(R.string.downloads_write_permission)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.runOnIdle {
            gate { calls++ }
            deliver(storage, PackageManager.PERMISSION_GRANTED)
            check(calls == 6 && launches == 7)
        }
    }

    @Test fun backgroundPlaybackDoesNotBlockOrShowDownloadAdviceOnPermissionFailure() {
        val notification = "android.permission.POST_NOTIFICATIONS"
        var launches = 0
        var pendingCode = 0
        var calls = 0
        var decisions = 0
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                         input: I, options: ActivityOptionsCompat?) {
                check((input as Array<*>).single() == notification)
                pendingCode = requestCode
                when (++launches) {
                    1 -> throw android.content.ActivityNotFoundException()
                    2 -> throw SecurityException()
                }
            }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        lateinit var gate: (() -> Unit) -> Unit
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MaterialTheme {
                    gate = rememberPermissionGate(false, { decisions++ }) {
                        if (decisions == 0) PermissionRequest(PermissionStep.NOTIFICATIONS, notification) else null
                    }
                }
            }
        }
        ui.runOnIdle {
            repeat(2) { gate { calls++ } }
            check(launches == 2 && calls == 2 && decisions == 0)
            gate { calls++ }
            check(launches == 3 && calls == 2)
            check(registry.dispatchResult(pendingCode, emptyMap<String, Boolean>()))
            check(calls == 3 && decisions == 0)
            gate { calls++ }
            check(registry.dispatchResult(pendingCode, mapOf(notification to false)))
            check(calls == 4 && decisions == 1)
            gate { calls++ }
            check(launches == 4 && calls == 5 && decisions == 1)
        }
        ui.onNodeWithText(app.getString(R.string.downloads_permission)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.downloads_write_permission)).assertDoesNotExist()
    }

    @Test fun permissionSettingsStayInDebugPackageAndDenialCanBeDismissed() {
        val pkg = app.packageName
        check(pkg.endsWith(".nativedebug"))
        val storage = permissionSettings(pkg, false).single()
        check(storage.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        check(storage.dataString == "package:$pkg")
        val notifications = permissionSettings(pkg, true)
        check(notifications.last().dataString == storage.dataString)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            check(notifications.first().action == Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            check(notifications.first().getStringExtra(Settings.EXTRA_APP_PACKAGE) == pkg)
        } else check(notifications.size == 1)
        var dismissed = false
        ui.setContent { MaterialTheme { DownloadPermissionDialog(true) { dismissed = true } } }
        ui.onNodeWithText(app.getString(R.string.downloads_permission)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.runOnIdle { check(dismissed) }
    }

    @Test fun profileRestoresScrolledTileAfterToolbarAndSystemBack() {
        val groups = listOf(SettingsGroup.Display, SettingsGroup.Content)
        ui.setContent {
            OfflineReviewTheme {
                val nav = rememberNavController()
                NavHost(nav, "profile", Modifier.wrapContentHeight().height(320.dp)) {
                    composable("profile") {
                        ProfileHub(emptyMap<String, Any>()) { nav.navigate(it) }
                    }
                    for (group in groups) {
                        composable(group.route) {
                            Section(group.title, { nav.popBackStack() }) {
                                SettingsScreen(group, emptyMap<String, Any>()) { error("Unexpected navigation") }
                            }
                        }
                    }
                }
            }
        }
        for (group in groups) {
            val tile = ui.onNode(hasText(app.getString(group.title)) and hasClickAction())
            tile.performScrollTo().assertIsDisplayed()
            val top = tile.getUnclippedBoundsInRoot().top
            tile.performClick()
            val header = hasAnyAncestor(hasTestTag("section-header"))
            val title = hasText(app.getString(group.title)) and header
            awaitNode(title)
            ui.onNode(title).assertIsDisplayed()
            if (group == SettingsGroup.Display) {
                ui.onNodeWithText(app.getString(R.string.haru_language)).assertIsDisplayed()
                ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
            } else {
                ui.onNodeWithText(app.getString(R.string.haru_default_orientation)).assertIsDisplayed()
                ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            }
            awaitNode(hasTestTag("profile-R34"))
            ui.waitForIdle()
            ui.onNodeWithTag("section-header").assertDoesNotExist()
            val restored = tile.assertIsDisplayed().getUnclippedBoundsInRoot().top
            check(kotlin.math.abs((restored - top).value) < 1.1f)
        }
    }

    @Test fun profileHubKeepsAccountSpacingAndSettingsOrderAcrossReturn() {
        val routes = listOf(
            R.string.hub_appearance to "settings/Display", R.string.hub_playback to "settings/Playback",
            R.string.hub_content to "settings/Content", R.string.downloads_settings to "download-settings",
            R.string.hub_translation to "translations", R.string.hub_privacy to "settings/Privacy",
            R.string.haru_about to "settings/About",
        )
        val dark = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme(dark.value) {
                val nav = rememberNavController()
                NavHost(nav, "profile", Modifier.fillMaxSize()) {
                    composable("profile") {
                        Column(Modifier.fillMaxSize()) {
                            Column(Modifier.weight(1f).fillMaxWidth()) {
                                ProfileHub(emptyMap<String, Any>()) { route ->
                                    nav.navigate(route) { launchSingleTop = true }
                                }
                            }
                            HaruBottomBar("profile", tabs) { error("Unexpected navigation") }
                        }
                    }
                    for ((_, route) in routes) {
                        composable(route) { entry ->
                            Section(R.string.haru_profile, { nav.popBackStack() }) {
                                Text(requireNotNull(entry.destination.route))
                            }
                        }
                    }
                }
            }
        }
        fun bounds(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot()
        val rule = bounds(ui.onNodeWithTag("profile-R34"))
        val hanime = bounds(ui.onNodeWithTag("profile-HANIME"))
        val tiles = routes.map { (label, _) -> ui.onNodeWithText(app.getString(label)) }
        val positions = tiles.map { bounds(it) }
        fun near(actual: Float, expected: Float) = check(kotlin.math.abs(actual - expected) < 1.1f)
        near((hanime.top - rule.bottom).value, 1f)
        check(positions.first().top - hanime.bottom >= 16.dp)
        positions.zipWithNext().forEachIndexed { index, (a, b) ->
            if (index == 4) check(b.top - a.bottom >= 16.dp) else near((b.top - a.bottom).value, 1f)
        }
        ui.onNodeWithTag("main-navigation").assertHeightIsEqualTo(68.dp)
        captureOfflineReview("profile-hub-top")
        ui.runOnIdle { dark.value = true }
        near(bounds(ui.onNodeWithTag("profile-HANIME")).top.value, hanime.top.value)
        captureOfflineReview("profile-hub-top-dark")
        ui.runOnIdle { dark.value = false }
        tiles.forEachIndexed { index, tile ->
            tile.performScrollTo().assertIsDisplayed()
            val top = bounds(tile).top.value
            if (index == tiles.lastIndex) captureOfflineReview("profile-hub-bottom")
            tile.performClick()
            ui.onNodeWithText(routes[index].second).assertIsDisplayed()
            ui.onNodeWithTag("main-navigation").assertDoesNotExist()
            ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
            ui.onNodeWithTag("main-navigation").assertIsDisplayed()
            tile.assertIsDisplayed()
            near(bounds(tile).top.value, top)
        }
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    @Test fun offlineWebViewRecognizesOnlyCompleteHanimeLoginMarkers() {
        check(app.packageName.endsWith(".nativedebug"))
        val ready = java.util.concurrent.CountDownLatch(1)
        val local = "https://offline.invalid/login"
        lateinit var view: android.webkit.WebView
        ui.setContent {
            androidx.compose.ui.viewinterop.AndroidView(factory = { context ->
                android.webkit.WebView(context).apply {
                    view = this
                    settings.blockNetworkLoads = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.javaScriptEnabled = true
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun onPageFinished(view: android.webkit.WebView, url: String) {
                            if (url == local) ready.countDown()
                        }
                    }
                    loadDataWithBaseURL(local, "<html><body><main></main></body></html>", "text/html", "UTF-8", local)
                }
            }, onRelease = { it.destroy() })
        }
        check(ready.await(15, java.util.concurrent.TimeUnit.SECONDS)) { "Offline document did not finish" }
        fun inspectMarker(change: String = ""): String {
            val result = kotlinx.coroutines.CompletableDeferred<String>()
            ui.runOnIdle {
                check(view.settings.blockNetworkLoads && view.url == local)
                val marker = com.hanestl.flule34.account.HANIME_LOGIN_MARKER
                view.evaluateJavascript(change + ";" + marker) { result.complete(it ?: "null") }
            }
            return runBlocking { withTimeout(5_000) { result.await() } }
        }
        // Only the state machine sees a synthetic official address. The WebView stays offline.
        val checks = com.hanestl.flule34.account.WebLoginChecks()
        val url = Site.HANIME.base + "/login"
        checks.offer(Site.HANIME, true, url)
        val form = requireNotNull(checks.form)
        fun expectIncomplete(change: String) {
            val marker = inspectMarker(change)
            check(marker == "false")
            checks.onMarker(form, url, marker)
            check(checks.takeIfIdle(false) == null)
        }
        expectIncomplete("")
        expectIncomplete("var link = document.createElement('a'); link.id = 'user-modal-trigger'; " +
            "link.href = '/user/42'; document.body.appendChild(link)")
        expectIncomplete("var label = document.createElement('span'); label.id = 'user-modal-name'; " +
            "label.textContent = '   '; document.body.appendChild(label)")
        expectIncomplete("document.querySelector('a').href = '/user/invalid'; document.querySelector('span').textContent = 'Offline'")
        val marker = inspectMarker("document.querySelector('a').href = '/user/42'")
        check(marker == "true")
        checks.reset()
        checks.offer(Site.HANIME, true, url)
        checks.onMarker(form, url, marker)
        check(checks.takeIfIdle(false) == null)
        val fresh = requireNotNull(checks.form)
        checks.onMarker(fresh, url, inspectMarker())
        check(checks.takeIfIdle(false) === fresh)
        checks.onMarker(fresh, url, marker)
        check(checks.takeIfIdle(false) == null)
    }

    @Test fun compactWebLoginShowsFullHanimeHintOnlyOnTheLoginPage() {
        val resources = reviewLocales()
        val current = androidx.compose.runtime.mutableStateOf(resources.first().second)
        val site = androidx.compose.runtime.mutableStateOf(Site.HANIME)
        val login = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent {
            OfflineReviewTheme {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalResources provides current.value) {
                    Column(Modifier.wrapContentWidth().width(320.dp).testTag("compact-web-login")) {
                        com.hanestl.flule34.account.OfficialPageHeader(site.value, login.value, "example.org",
                            false, 100, {}, {}, {})
                    }
                }
            }
        }
        for ((tag, localized) in resources) {
            ui.runOnIdle { current.value = localized; site.value = Site.HANIME; login.value = true }
            val hint = localized.getString(R.string.websignin_hint)
            val title = localized.getString(R.string.signin_web_title)
            val header = ui.onNodeWithTag("compact-web-login").assertWidthIsEqualTo(320.dp).getUnclippedBoundsInRoot()
            assertFullLabel(title, tag)
            assertFullLabel(hint, tag)
            val bounds = ui.onNodeWithText(hint).getUnclippedBoundsInRoot()
            val host = ui.onNodeWithText("example.org").getUnclippedBoundsInRoot()
            check(bounds.top >= host.bottom + 7.dp && bounds.bottom <= header.bottom - 7.dp)
            check(bounds.left >= header.left + 39.dp && bounds.right <= header.right - 15.dp)
            captureOfflineReview("signin-web-header-$tag")
            ui.runOnIdle { login.value = false }
            ui.onNodeWithText(hint).assertDoesNotExist()
            ui.runOnIdle { site.value = Site.R34; login.value = true }
            ui.onNodeWithText(hint).assertDoesNotExist()
            ui.onNodeWithText(title).assertDoesNotExist()
        }
    }

    @Test fun hanimeWebHeaderSeparatesLoginFromVerificationAndGuardsBusyActions() {
        val login = androidx.compose.runtime.mutableStateOf(true)
        val busy = androidx.compose.runtime.mutableStateOf(false)
        var refreshes = 0
        var finishes = 0
        var closes = 0
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.width(320.dp)) {
                    com.hanestl.flule34.account.OfficialPageHeader(Site.HANIME, login.value, "example.org",
                        busy.value, 45, { closes++ }, { refreshes++ }, { finishes++ })
                }
            }
        }
        val title = app.getString(R.string.signin_web_title)
        ui.onNodeWithText(title).assertIsDisplayed()
        ui.onNodeWithText("example.org").assertIsDisplayed()
        val refresh = ui.onNodeWithContentDescription(app.getString(R.string.account_refresh))
        val done = ui.onNodeWithText(app.getString(R.string.account_done))
        refresh.performClick()
        done.performClick()
        ui.runOnIdle { check(refreshes == 1 && finishes == 1); busy.value = true }
        refresh.assertIsNotEnabled()
        done.assertIsNotEnabled()
        ui.onNodeWithContentDescription(app.getString(R.string.account_close)).performClick()
        ui.runOnIdle { check(closes == 1); login.value = false }
        ui.onNodeWithText(title).assertDoesNotExist()
        ui.onNodeWithText(Site.HANIME.label).assertIsDisplayed()
    }

    @Test fun verificationReturnClearsRulePasswordAndDisposalClearsTheDraft() {
        val errorId = mutableIntStateOf(0)
        val inWeb = androidx.compose.runtime.mutableStateOf(false)
        val shown = androidx.compose.runtime.mutableStateOf(true)
        val generation = mutableIntStateOf(0)
        lateinit var draft: com.hanestl.flule34.account.LoginDraft
        ui.setContent {
            OfflineReviewTheme {
                if (shown.value) {
                    val current = androidx.compose.runtime.key(generation.intValue) {
                        com.hanestl.flule34.account.rememberLoginDraft(Site.R34)
                    }
                    draft = current
                    if (inWeb.value) {
                        androidx.compose.material3.TextButton(onClick = { inWeb.value = false }) { Text("Return to form") }
                    } else {
                        com.hanestl.flule34.account.LoginForm(Site.R34, false, errorId.intValue,
                            clearError = { errorId.intValue = 0 }, onWeb = { inWeb.value = true }, draft = current,
                            openWebsite = { error("Unexpected link") },
                        ) { _, _, _ -> error("Unexpected submission") }
                    }
                }
            }
        }
        val email = ui.onNodeWithTag("signin-email")
        val password = ui.onNodeWithTag("signin-password")
        email.performTextInput("offline@example.invalid")
        password.performTextInput("fixture")
        val show = ui.onNodeWithContentDescription(app.getString(R.string.signin_form_show))
        show.performScrollTo().performClick()
        ui.runOnIdle { errorId.intValue = R.string.account_verify }
        ui.onNodeWithText(app.getString(R.string.account_verify)).performScrollTo().performClick()
        password.assertDoesNotExist()
        ui.onNodeWithText("Return to form").performClick()
        show.assertExists()
        email.assertTextContains("offline@example.invalid")
        val previous = ui.runOnIdle {
            check(draft.password.isEmpty() && errorId.intValue == 0)
            generation.intValue++
            draft
        }
        ui.runOnIdle {
            check(previous.password.isEmpty() && previous.email.isEmpty())
            check(draft !== previous && draft.password.isEmpty() && draft.email.isEmpty())
        }
        password.performTextInput("fixture")
        ui.runOnIdle { shown.value = false }
        ui.runOnIdle { check(draft.password.isEmpty() && draft.email.isEmpty()) }
    }

    @Test fun loginPauseMasksRuleDraftWithoutSubmitting() {
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = androidx.lifecycle.LifecycleRegistry(this)
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        ui.setContent {
            OfflineReviewTheme {
                CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) {
                    com.hanestl.flule34.account.LoginForm(Site.R34, false, 0, {},
                        onWeb = { error("Unexpected web login") },
                        openWebsite = { error("Unexpected link") },
                    ) { _, _, _ -> error("Unexpected submission") }
                }
            }
        }
        val show = ui.onNodeWithContentDescription(app.getString(R.string.signin_form_show))
        val hide = ui.onNodeWithContentDescription(app.getString(R.string.signin_form_hide))
        val password = ui.onNodeWithTag("signin-password")
        password.performTextReplacement("fixture")
        show.performClick()
        hide.assertIsDisplayed()
        password.assertTextContains("fixture")
        ui.runOnIdle {
            owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.CREATED
            owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
        }
        hide.assertDoesNotExist()
        show.assertIsDisplayed().performClick()
        password.assertTextContains("fixture")
        hide.performClick()
        ui.runOnIdle { owner.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.DESTROYED }
    }

    @Test fun ruleLoginExternalLinksMaskTheFieldAndClearStaleFeedback() {
        val errorId = mutableIntStateOf(0)
        val destinations = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.LoginForm(Site.R34, false, errorId.intValue,
                    clearError = { errorId.intValue = 0 }, onWeb = { error("Unexpected web login") },
                    openWebsite = { destinations.add(it); errorId.intValue = R.string.signin_form_open_failed },
                ) { _, _, _ -> error("An empty form must never submit") }
            }
        }
        val show = app.getString(R.string.signin_form_show)
        val hide = app.getString(R.string.signin_form_hide)
        val failed = app.getString(R.string.signin_form_open_failed)
        for (label in listOf(R.string.signin_form_register, R.string.signin_form_forgot)) {
            ui.onNodeWithContentDescription(show).performScrollTo().performClick()
            ui.onNodeWithContentDescription(hide).assertExists()
            ui.onNodeWithText(app.getString(label)).performScrollTo().performClick()
            ui.onNodeWithContentDescription(show).assertExists()
            ui.onNodeWithContentDescription(hide).assertDoesNotExist()
            ui.onNodeWithText(failed).assertIsDisplayed()
            ui.onNodeWithTag("signin-submit").performScrollTo().performClick()
            ui.onNodeWithText(failed).assertDoesNotExist()
            ui.onNodeWithTag("signin-email").assertIsFocused()
            ui.onNodeWithText(app.getString(R.string.signin_form_need_email), useUnmergedTree = true).assertIsDisplayed()
        }
        ui.runOnIdle { check(destinations == listOf("/signup/", "/reset-password/")) }
    }

    @Test fun ruleLoginRetryHidesStaleVerificationAndDisablesActions() {
        val busy = androidx.compose.runtime.mutableStateOf(false)
        val errorId = mutableIntStateOf(R.string.account_verify)
        var webRequests = 0
        val destinations = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    com.hanestl.flule34.account.LoginForm(Site.R34, busy.value, errorId.intValue,
                        clearError = { errorId.intValue = 0 }, onWeb = { webRequests++ },
                        openWebsite = { destinations.add(it) },
                    ) { _, _, _ -> error("Unexpected login request") }
                }
            }
        }
        val verify = hasText(app.getString(R.string.signin_form_verify))
        val register = hasText(app.getString(R.string.signin_form_register))
        val forgot = hasText(app.getString(R.string.signin_form_forgot))
        val challenge = hasText(app.getString(R.string.account_verify)) and hasClickAction()
        ui.onNode(verify).assertIsDisplayed()
        ui.onNode(challenge).performClick()
        ui.runOnIdle { check(errorId.intValue == 0); errorId.intValue = R.string.account_verify; busy.value = true }
        ui.onNode(verify).assertDoesNotExist()
        ui.onNode(challenge).assertDoesNotExist()
        ui.onNodeWithTag("signin-submit").assertIsNotEnabled()
        val progress = ui.onNodeWithContentDescription(app.getString(R.string.signin_form_busy))
        progress.assertIsDisplayed()
        ui.onNodeWithTag("signin-email").assertIsNotEnabled()
        ui.onNodeWithTag("signin-password").assertIsNotEnabled()
        ui.onNode(register).assertIsNotEnabled()
        ui.onNode(forgot).assertIsNotEnabled()
        ui.runOnIdle { busy.value = false; errorId.intValue = 0 }
        progress.assertDoesNotExist()
        ui.onNodeWithTag("signin-submit").assertIsEnabled()
        ui.onNode(register).performClick()
        ui.onNode(forgot).performClick()
        ui.runOnIdle {
            check(webRequests == 1)
            check(destinations == listOf("/signup/", "/reset-password/"))
        }
    }

    @Test fun offlineLoginImeFailureAndButtonRetryKeepFeedbackInView() {
        checkIsolatedPackage()
        val busy = androidx.compose.runtime.mutableStateOf(false)
        val errorId = mutableIntStateOf(0)
        val height = mutableIntStateOf(240)
        var submissions = 0
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(Modifier.height(height.intValue.dp)) {
                        com.hanestl.flule34.account.LoginForm(Site.R34, busy.value, errorId.intValue,
                            clearError = { errorId.intValue = 0 },
                            onWeb = { error("Unexpected web login") },
                            openWebsite = { error("Unexpected external link") },
                        ) { _, _, _ ->
                            check(!busy.value)
                            submissions++
                            busy.value = true
                        }
                    }
                }
            }
        }
        val email = ui.onNodeWithTag("signin-email")
        val password = ui.onNodeWithTag("signin-password")
        val submit = ui.onNodeWithTag("signin-submit")
        val failure = ui.onNodeWithText(app.getString(R.string.signin_form_failed))
        fun fullyVisible(node: SemanticsNodeInteraction) {
            val viewport = ui.onNodeWithTag("signin-R34").getUnclippedBoundsInRoot()
            val bounds = node.assertIsDisplayed().getUnclippedBoundsInRoot()
            check(bounds.top >= viewport.top - 1.dp && bounds.bottom <= viewport.bottom + 1.dp)
        }
        email.performScrollTo().performClick().performTextInput("offline@example.invalid")
        email.performImeAction()
        password.assertIsFocused().performTextInput("fixture")
        password.performImeAction()
        fullyVisible(submit.assertIsNotEnabled())
        ui.runOnIdle {
            check(submissions == 1)
            height.intValue = 520
            busy.value = false
            errorId.intValue = R.string.signin_form_failed
        }
        fullyVisible(failure)
        ui.runOnIdle { height.intValue = 240 }
        fullyVisible(failure)
        fullyVisible(submit.assertIsEnabled())
        email.performScrollTo().performTextReplacement("retry@example.invalid")
        failure.assertDoesNotExist()
        password.assertTextContains("").performScrollTo().performTextInput("fixture")
        submit.performScrollTo().performClick()
        fullyVisible(submit.assertIsNotEnabled())
        ui.runOnIdle { check(submissions == 2) }
    }

    @Test fun ruleLoginKeepsEditingFieldVisibleWhenKeyboardShrinksFailedForm() {
        val height = androidx.compose.runtime.mutableStateOf(420.dp)
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.LoginForm(Site.R34, false, R.string.signin_form_failed,
                    clearError = {}, onWeb = { error("Unexpected web login") },
                    modifier = Modifier.height(height.value), openWebsite = { error("Unexpected website") },
                    login = { _, _, _ -> error("Unexpected submission") })
            }
        }
        val email = ui.onNodeWithTag("signin-email")
        val password = ui.onNodeWithTag("signin-password")
        email.performScrollTo().performClick().assertIsFocused()
        ui.runOnIdle { height.value = 112.dp }
        ui.waitForIdle()
        email.assertIsFocused().assertIsDisplayed()
        email.performImeAction()
        ui.waitForIdle()
        password.assertIsFocused().assertIsDisplayed()
        ui.runOnIdle { height.value = 96.dp }
        ui.waitForIdle()
        password.assertIsFocused().assertIsDisplayed()
    }

    @Test fun compactLoginRevealsVerificationAndWebActionWithoutManualScrolling() {
        val errorId = mutableIntStateOf(0)
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(Modifier.height(240.dp)) {
                        com.hanestl.flule34.account.LoginForm(Site.R34, false, errorId.intValue, {},
                            onWeb = { error("Unexpected web navigation") },
                            openWebsite = { error("Unexpected external navigation") },
                        ) { _, _, _ -> error("Unexpected login request") }
                    }
                }
            }
        }
        ui.onNodeWithTag("signin-email").assertIsDisplayed()
        ui.runOnIdle { errorId.intValue = R.string.account_verify }
        val hint = ui.onNodeWithText(app.getString(R.string.signin_form_verify)).assertIsDisplayed()
        val button = ui.onNodeWithText(app.getString(R.string.account_verify)).assertIsDisplayed()
        val viewport = ui.onNodeWithTag("signin-R34").getUnclippedBoundsInRoot()
        check(hint.getUnclippedBoundsInRoot().top >= viewport.top - 1.dp)
        check(button.getUnclippedBoundsInRoot().bottom <= viewport.bottom + 1.dp)
        captureOfflineReview("signin-r34-verification")
    }

    @Test fun compactRuleLoginValidatesEmptyFieldsAndKeepsActionsReachable() {
        val compact = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(if (compact.value) Modifier.height(240.dp) else Modifier) {
                        com.hanestl.flule34.account.LoginForm(Site.R34, false, 0, {},
                            onWeb = { error("Unexpected web navigation") },
                            openWebsite = { error("Unexpected external navigation") },
                        ) { _, _, _ -> error("An empty form must never submit") }
                    }
                }
            }
        }
        val email = ui.onNodeWithTag("signin-email")
        val password = ui.onNodeWithTag("signin-password")
        val next = ui.onNodeWithText(app.getString(R.string.account_login))
        val register = ui.onNodeWithText(app.getString(R.string.signin_form_register))
        val forgot = ui.onNodeWithText(app.getString(R.string.signin_form_forgot))
        ui.onNodeWithText(app.getString(R.string.signin_form_need_email)).assertDoesNotExist()
        ui.onNodeWithContentDescription(app.getString(R.string.signin_form_show)).assertIsDisplayed()
        forgot.assertIsDisplayed()
        captureOfflineReview("signin-r34-empty")
        val show = app.getString(R.string.signin_form_show)
        val hide = app.getString(R.string.signin_form_hide)
        ui.onNodeWithContentDescription(show).performTouchInput { longClick() }
        ui.onNodeWithText(show).assertIsDisplayed()
        ui.onNodeWithContentDescription(hide).assertDoesNotExist()
        ui.mainClock.advanceTimeBy(2000)
        ui.onNodeWithContentDescription(show).performClick()
        ui.onNodeWithContentDescription(hide).performTouchInput { longClick() }
        ui.onNodeWithText(hide).assertIsDisplayed()
        ui.mainClock.advanceTimeBy(2000)
        ui.onNodeWithContentDescription(hide).performClick()
        ui.runOnIdle { compact.value = true }
        fun checkErrorInView(message: Int) {
            val viewport = ui.onNodeWithTag("signin-R34").getUnclippedBoundsInRoot()
            val hint = ui.onNodeWithText(app.getString(message), useUnmergedTree = true)
                .assertIsDisplayed().getUnclippedBoundsInRoot()
            check(hint.top >= viewport.top && hint.bottom <= viewport.bottom)
        }
        next.performScrollTo().assertIsDisplayed().performClick()
        email.assertIsFocused()
        checkErrorInView(R.string.signin_form_need_email)
        email.performImeAction()
        password.assertIsFocused()
        checkErrorInView(R.string.signin_form_need_password)
        password.performImeAction()
        email.assertIsFocused()
        checkErrorInView(R.string.signin_form_need_email)
        register.performScrollTo().assertIsDisplayed()
        forgot.performScrollTo().assertIsDisplayed()
    }

    @Test fun profileSimultaneousTapsKeepOnlyTheFirstLoginSheet() {
        check(app.packageName.endsWith(".nativedebug"))
        val accounts = androidx.compose.runtime.mutableStateOf(emptyMap<String, String>())
        setLoginContent {
            OfflineReviewTheme {
                val nav = rememberNavController()
                NavHost(nav, "profile", Modifier.fillMaxSize()) {
                    composable("profile") { page ->
                        ProfileHub(accounts.value, loadProfile = { null },
                            isCurrent = { nav.currentBackStackEntry === page }) { nav.navigate(it) }
                    }
                    composable(SettingsGroup.Display.route) {
                        Section(R.string.hub_appearance, { nav.popBackStack() }) { Text("Offline settings") }
                    }
                    composable("download-settings") { Text("Unexpected downloads") }
                }
            }
        }
        fun tap(node: SemanticsNodeInteraction) = requireNotNull(node
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
        fun click(site: Site) = tap(ui.onNodeWithTag("profile-${site.name}"))
        fun tile(label: Int) = tap(ui.onNodeWithText(app.getString(label)))
        for (first in Site.entries) {
            val other = Site.entries.single { it != first }
            val firstTap = click(first)
            val otherTap = click(other)
            val settings = tile(R.string.hub_appearance)
            val downloads = tile(R.string.downloads_settings)
            ui.runOnIdle { firstTap(); settings(); downloads(); otherTap(); firstTap() }
            val sheet = hasTestTag("signin-${first.name}")
            assertLoginSurface(first)
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(if (first == Site.R34) 2 else 0)
            ui.runOnIdle { accounts.value = mapOf("account_${first.name}_id" to "42") }
            ui.waitUntil(5000) { ui.onAllNodes(sheet).fetchSemanticsNodes().isEmpty() }
            // The signed-out card was disposed. Replaying its detached Clickable is not a user tap.
            ui.onNodeWithTag("profile-${first.name}").assertIsDisplayed()
            assertLoginClosed()
            ui.runOnIdle { accounts.value = emptyMap() }
            ui.onNodeWithTag("profile-${first.name}").assertTextContains(app.getString(R.string.hub_signed_out))
            assertLoginClosed()
            val openSettings = tile(R.string.hub_appearance)
            val lateLogin = click(first)
            val lateDownload = tile(R.string.downloads_settings)
            ui.runOnIdle { openSettings(); lateLogin(); lateDownload(); openSettings() }
            ui.onNodeWithText("Offline settings").assertIsDisplayed()
            assertLoginClosed()
            ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
            ui.onNodeWithTag("profile-${first.name}").assertIsDisplayed()
            assertLoginClosed()
        }
    }

    @Test fun profileLoginTracksOnlyTheSelectedSiteAndDoesNotReopenAfterSignOut() {
        check(app.packageName.endsWith(".nativedebug"))
        val values = androidx.compose.runtime.mutableStateOf(emptyMap<String, String>())
        val routes = mutableListOf<String>()
        setLoginContent {
            OfflineReviewTheme {
                ProfileHub(values.value, loadProfile = { null }) { routes.add(it) }
            }
        }
        for (site in Site.entries) {
            val other = Site.entries.single { it != site }
            val card = ui.onNodeWithTag("profile-${site.name}")
            val sheet = hasTestTag("signin-${site.name}")
            card.performScrollTo().performClick()
            assertLoginSurface(site)
            ui.runOnIdle { values.value = mapOf("account_${other.name}_id" to "73") }
            ui.onNode(sheet).assertIsDisplayed()
            ui.onNodeWithTag("signin-${other.name}").assertDoesNotExist()
            ui.runOnIdle { values.value = values.value + ("account_${site.name}_id" to "42") }
            ui.waitUntil(5000) { ui.onAllNodes(sheet).fetchSemanticsNodes().isEmpty() }
            assertLoginClosed()
            card.assertTextContains(app.getString(R.string.hub_user_id, "42")).performClick()
            ui.onNodeWithTag("profile-${other.name}").assertTextContains(app.getString(R.string.hub_user_id, "73"))
            ui.runOnIdle {
                check(routes == listOf("account/${site.name}"))
                routes.clear()
                values.value = emptyMap()
            }
            card.assertTextContains(app.getString(R.string.hub_signed_out))
            ui.onNode(sheet).assertDoesNotExist()
        }
    }

    @Test fun profileCardsOpenOnlyTheSelectedLoginSurface() {
        checkIsolatedPackage()
        val dark = androidx.compose.runtime.mutableStateOf(false)
        setLoginContent {
            OfflineReviewTheme(dark.value) {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                        ProfileHub(emptyMap<String, Any>()) { error("Unexpected route: $it") }
                    }
                    HaruBottomBar("profile", tabs) { error("Unexpected tab: $it") }
                }
            }
        }
        for (night in listOf(false, true)) {
            ui.runOnIdle { dark.value = night }
            for (site in Site.entries) {
                val card = hasTestTag("profile-${site.name}")
                ui.onNode(card).performScrollTo().performClick()
                val sheet = hasTestTag("signin-${site.name}")
                assertLoginSurface(site)
                val mode = if (night) "dark" else "light"
                val name = "signin-${site.name.lowercase()}-sheet-$mode"
                if (site == Site.R34) captureEmptyLoginSheet(name) else capturePlaylistOverlay(name, sheet)
                if (site == Site.HANIME && night) {
                    ui.onNodeWithContentDescription(app.getString(R.string.account_close)).performClick()
                } else pressDialogBack(sheet)
                ui.waitUntil(5000) { ui.onAllNodes(sheet).fetchSemanticsNodes().isEmpty() }
                assertLoginClosed()
                for (target in Site.entries) ui.onNodeWithTag("profile-${target.name}").assertExists()
                ui.onNode(card).assertIsDisplayed()
            }
        }
    }

    private fun reviewLocales() = listOf("zh", "en", "ja", "ko").map { tag ->
        val config = android.content.res.Configuration(app.resources.configuration).apply {
            setLocale(java.util.Locale.forLanguageTag(tag))
        }
        tag to app.createConfigurationContext(config).resources
    }

    private fun assertFullLabel(label: String, tag: String) {
        val node = ui.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        // The semantics paragraph may keep the available width even when Text wraps its content.
        val last = layout.lineCount - 1
        check(!layout.didOverflowHeight && layout.getLineEnd(last) == label.length) {
            "$tag: clipped $label, size=${layout.size}, lines=${layout.lineCount}, bottom=${layout.getLineBottom(last)}"
        }
        for (line in 0..last) {
            val width = layout.getLineRight(line) - layout.getLineLeft(line)
            check(!layout.isLineEllipsized(line) && width <= layout.size.width + 1f) {
                "$tag: $label, line $line width=$width, size=${layout.size}"
            }
        }
    }

    @Test fun compactLoginShowsOnlyTheSelectedSiteTitleInEachLanguage() {
        val resources = reviewLocales()
        val current = androidx.compose.runtime.mutableStateOf(resources.first().second)
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        ui.setContent {
            OfflineReviewTheme {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalResources provides current.value) {
                    Column(Modifier.wrapContentWidth().width(320.dp).testTag("compact-login")) {
                        if (site.value == Site.HANIME) {
                            com.hanestl.flule34.account.OfficialPageHeader(Site.HANIME, true, "example.org",
                                false, 100, {}, {}, {})
                        } else {
                            com.hanestl.flule34.account.LoginForm(Site.R34, false, 0, {},
                                onWeb = { error("Unexpected web navigation") },
                                openWebsite = { error("Unexpected external navigation") },
                            ) { _, _, _ -> error("Unexpected submission") }
                        }
                    }
                }
            }
        }
        for ((tag, localized) in resources) {
            val r34 = localized.getString(R.string.signin_form_r34_title)
            val hanime = localized.getString(R.string.signin_web_title)
            for (target in Site.entries) {
                ui.runOnIdle { current.value = localized; site.value = target }
                ui.onNodeWithTag("compact-login").assertWidthIsEqualTo(320.dp)
                assertFullLabel(if (target == Site.R34) r34 else hanime, tag)
                ui.onNodeWithText(if (target == Site.R34) hanime else r34).assertDoesNotExist()
                if (target == Site.HANIME) {
                    ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
                    assertFullLabel(localized.getString(R.string.websignin_hint), tag)
                    assertFullLabel(localized.getString(R.string.account_done), tag)
                    captureOfflineReview("signin-hanime-compact-$tag")
                    continue
                }
                val form = ui.onNodeWithTag("signin-${target.name}").getUnclippedBoundsInRoot()
                val email = ui.onNodeWithTag("signin-email").assertIsDisplayed().getUnclippedBoundsInRoot()
                val password = ui.onNodeWithTag("signin-password").assertIsDisplayed().getUnclippedBoundsInRoot()
                check(kotlin.math.abs((email.left - form.left - 24.dp).value) < 1f)
                check(kotlin.math.abs((form.right - email.right - 24.dp).value) < 1f)
                check(email.left == password.left && email.right == password.right)
                check(kotlin.math.abs((password.top - email.bottom - 12.dp).value) < 1f)
                assertFullLabel(localized.getString(R.string.account_login), tag)
                assertFullLabel(localized.getString(R.string.signin_form_register), tag)
                assertFullLabel(localized.getString(R.string.signin_form_forgot), tag)
                captureOfflineReview("signin-${target.name.lowercase()}-compact-$tag")
            }
        }
    }

    @Test fun largeLibraryTabsAndArtistBellStayReachableInAllLanguages() {
        val locales = reviewLocales()
        val current = androidx.compose.runtime.mutableStateOf(locales.first().second)
        val site = androidx.compose.runtime.mutableStateOf(Site.HANIME)
        val title = "Independent Artist Studio"
        ui.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            CompositionLocalProvider(androidx.compose.ui.platform.LocalResources provides current.value,
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density, 1.85f)) {
                MaterialTheme {
                    androidx.compose.runtime.key(site.value, current.value) {
                        Column(Modifier.width(320.dp)) {
                            val item = Detail(Video(site.value, "7", "Sample", ""), emptyList(), artists = listOf(title))
                            val action = com.hanestl.flule34.account.ArtistSubscription(true, false) { error("write") }
                            VideoArtists(item, subscription = action, collectionSubscription = { action }) { _, _ -> }
                            com.hanestl.flule34.account.AccountLibraryContent(site.value, "42") { _, _ -> }
                        }
                    }
                }
            }
        }
        for ((tag, strings) in locales) for (source in Site.entries) {
            ui.runOnIdle { current.value = strings; site.value = source }
            assertFullLabel(title, tag)
            if (source == Site.HANIME) {
                val bell = "${strings.getString(R.string.account_unfollow)}，$title"
                ui.onNodeWithContentDescription(bell).assertIsDisplayed().assertHasClickAction()
                    .assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
            }
            val tabs = listOf(R.string.libscope_history, R.string.account_lists, R.string.libscope_following) +
                if (source == Site.HANIME) listOf(R.string.libscope_likes, R.string.account_saved)
                else listOf(R.string.account_favorites)
            for (id in tabs) {
                val label = strings.getString(id)
                val tab = ui.onNodeWithText(label).assertHasClickAction()
                if (source == Site.HANIME) tab.performScrollTo()
                tab.assertIsDisplayed()
                assertFullLabel(label, tag)
            }
        }
    }

    @Test fun narrowLibraryScopesKeepLocalizedLabelsVisibleAndSelectable() {
        val resources = reviewLocales()
        val current = androidx.compose.runtime.mutableStateOf(resources.first().second)
        ui.setContent {
            OfflineReviewTheme {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalResources provides current.value) {
                    Column(Modifier.wrapContentWidth().width(320.dp).testTag("compact-library")) {
                        com.hanestl.flule34.account.LibraryScopes(emptyMap<String, Any>(), {}, {},
                            shelf = { _, _ -> Text("Offline history") },
                            account = { site ->
                                com.hanestl.flule34.account.AccountLibraryContent(site, "42") { _, active ->
                                    if (active) Text("offline:${site.name}")
                                }
                            }) { _, _ -> Text("Offline library") }
                    }
                }
            }
        }
        for ((tag, localized) in resources) {
            ui.runOnIdle { current.value = localized }
            ui.onNodeWithTag("compact-library").assertWidthIsEqualTo(320.dp)
            captureOfflineReview("library-compact-fit-$tag")
            val local = localized.getString(R.string.haru_local_device)
            val labels = mapOf("local" to local, "rule34video" to Site.R34.label, "hanime" to Site.HANIME.label)
            for ((id, label) in labels) {
                assertFullLabel(label, tag)
                val button = ui.onNodeWithText(label).getUnclippedBoundsInRoot()
                val text = ui.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
                val icon = ui.onNodeWithTag("scope-icon-$id", useUnmergedTree = true).getUnclippedBoundsInRoot()
                check(icon.left >= button.left && icon.right <= text.left && text.right <= button.right &&
                    text.top >= button.top && text.bottom <= button.bottom &&
                    icon.top >= button.top && icon.bottom <= button.bottom) {
                    "$tag: $label outside segment: button=$button icon=$icon text=$text"
                }
            }
            ui.onNodeWithText(local).assertIsSelected()
            fun checkTabs(ids: List<Int>) {
                val host = ui.onNodeWithTag("compact-library").getUnclippedBoundsInRoot()
                val labels = ids.map { localized.getString(it) }
                val buttons = labels.map { ui.onNodeWithText(it).assertHasClickAction().getUnclippedBoundsInRoot() }
                val width = buttons.first().right - buttons.first().left
                val cell = (host.right - host.left) / ids.size
                val scroll = width > cell + 1.dp
                if (scroll) check(36.dp * localized.configuration.fontScale > cell)
                else check(kotlin.math.abs((cell - width).value) < 1.1f)
                buttons.forEachIndexed { index, tab ->
                    check(kotlin.math.abs((tab.right - tab.left - width).value) < 1.1f &&
                        (index == 0 || kotlin.math.abs((tab.left - buttons[index - 1].right).value) < 1.1f) &&
                        tab.top == buttons.first().top && tab.bottom == buttons.first().bottom) {
                        "$tag: expected equal-width adjacent tabs, got $buttons"
                    }
                    val button = ui.onNodeWithText(labels[index])
                    if (scroll) button.performScrollTo()
                    button.assertIsDisplayed()
                    assertFullLabel(labels[index], tag)
                }
            }
            checkTabs(listOf(R.string.libscope_history, R.string.storage_libraries,
                R.string.local_shelf_later, R.string.libscope_downloads))
            ui.onNodeWithText(localized.getString(R.string.storage_libraries)).performClick().assertIsSelected()
            for (site in Site.entries) {
                ui.onNodeWithText(site.label).performClick().assertIsSelected()
                ui.onNodeWithText("offline:${site.name}").assertIsDisplayed()
                val common = listOf(R.string.libscope_history, R.string.account_lists, R.string.libscope_following)
                checkTabs(common + if (site == Site.HANIME) listOf(R.string.libscope_likes, R.string.account_saved)
                    else listOf(R.string.account_favorites))
            }
            ui.onNodeWithText(local).performClick().assertIsSelected()
            ui.onNodeWithText("Offline library").assertIsDisplayed()
        }
    }

    @Test fun librarySkipsUnvisitedShelvesDuringMultiTabAnimation() {
        val site = androidx.compose.runtime.mutableStateOf(Site.R34)
        val opened = mutableListOf<Shelf>()
        ui.setContent {
            OfflineReviewTheme {
                androidx.compose.runtime.key(site.value) {
                    com.hanestl.flule34.account.AccountLibraryContent(site.value, "42") { shelf, active ->
                        androidx.compose.runtime.DisposableEffect(shelf) {
                            opened.add(shelf)
                            onDispose {}
                        }
                        if (active) Text("Offline ${shelf.name}")
                    }
                }
            }
        }
        for (target in listOf(Site.R34, Site.HANIME)) {
            if (target != site.value) ui.runOnIdle { opened.clear(); site.value = target }
            ui.onNodeWithText("Offline HISTORY").assertIsDisplayed()
            val hanime = target == Site.HANIME
            val last = if (hanime) Shelf.LIKES else Shelf.FAVORITES
            val title = if (hanime) R.string.libscope_likes else R.string.account_favorites
            ui.onNodeWithText(app.getString(title)).assertIsDisplayed().performClick()
            ui.onNodeWithText("Offline ${last.name}").assertIsDisplayed()
            ui.runOnIdle { check(opened == listOf(Shelf.HISTORY, last)) { "Unexpected shelves: $opened" } }
            ui.onNodeWithText(app.getString(R.string.libscope_history)).assertIsDisplayed().performClick()
            ui.onNodeWithText("Offline HISTORY").assertIsDisplayed()
            ui.runOnIdle { check(opened.all { it == Shelf.HISTORY || it == last }) }
        }
    }

    @Test fun accountShelfStateRestoresOnlyForTheSameSignedInOwner() {
        val owner = androidx.compose.runtime.mutableStateOf<String?>("42")
        val other = androidx.compose.runtime.mutableStateOf("42")
        val visible = androidx.compose.runtime.mutableStateOf(true)
        ui.setContent {
            OfflineReviewTheme {
                val values = mapOf("account_HANIME_id" to owner.value, "account_R34_id" to other.value)
                val session = rememberLibrarySession(Site.HANIME, values)
                val scopes = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                if (visible.value) scopes.SaveableStateProvider("hanime") {
                    com.hanestl.flule34.account.AccountLibraryContent(Site.HANIME, owner.value, session) { shelf, active ->
                        if (shelf == Shelf.FOLLOWING && active) {
                            val draft = androidx.compose.runtime.saveable.rememberSaveable {
                                androidx.compose.runtime.mutableStateOf(false)
                            }
                            androidx.compose.material3.TextButton(onClick = { draft.value = true }) {
                                Text(if (draft.value) "Saved child" else "Fresh directory")
                            }
                        }
                    }
                } else Text("Other scope")
            }
        }
        val tab = ui.onNodeWithText(app.getString(R.string.libscope_following))
        val fresh = ui.onNodeWithText("Fresh directory")
        val saved = ui.onNodeWithText("Saved child")
        tab.assertIsDisplayed().performClick()
        awaitNode(hasText("Fresh directory"))
        fresh.performClick()
        saved.assertIsDisplayed()
        ui.runOnIdle { visible.value = false }
        ui.onNodeWithText("Other scope").assertIsDisplayed()
        ui.runOnIdle { other.value = "73" }
        ui.runOnIdle { visible.value = true }
        saved.assertIsDisplayed()
        ui.runOnIdle { visible.value = false }
        ui.onNodeWithText("Other scope").assertIsDisplayed()
        ui.runOnIdle { owner.value = null }
        ui.waitForIdle()
        ui.runOnIdle { owner.value = "42"; visible.value = true }
        tab.assertIsSelected()
        fresh.assertIsDisplayed()
        saved.assertDoesNotExist()
        fresh.performClick()
        ui.runOnIdle { visible.value = false }
        ui.onNodeWithText("Other scope").assertIsDisplayed()
        ui.runOnIdle { owner.value = "73"; visible.value = true }
        tab.assertIsSelected()
        fresh.assertIsDisplayed()
        saved.assertDoesNotExist()
        fresh.performClick()
        ui.runOnIdle { owner.value = "42" }
        fresh.assertIsDisplayed()
        fresh.performClick()
        ui.runOnIdle { owner.value = "  " }
        ui.onNodeWithTag("library-sign-in-prompt").assertIsDisplayed()
        ui.runOnIdle { owner.value = "42" }
        tab.assertIsSelected()
        fresh.assertIsDisplayed()
    }

    @Test fun offlineLibraryCentersSignInAndRestoresEachSiteTab() {
        val dark = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme(dark.value) {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                        com.hanestl.flule34.account.LibraryScopes(
                            mapOf("libraryOrder" to "hanime,rule34video,local"), {}, {},
                            shelf = { _, _ -> Text("Offline history") },
                            account = { site ->
                                com.hanestl.flule34.account.AccountLibraryContent(site, null) { _, _ -> error("Unexpected shelf") }
                            },
                        ) { _, _ -> Text("Offline library") }
                    }
                    HaruBottomBar("library", tabs) {}
                }
            }
        }
        fun scope(site: Site) = ui.onNode(hasText(site.label) and !hasAnyAncestor(hasTestTag("main-navigation")))
        val choices = listOf(Site.HANIME to R.string.libscope_likes, Site.R34 to R.string.account_favorites)
        scope(Site.HANIME).assertIsSelected()
        for ((site, title) in choices) {
            scope(site).performClick().assertIsSelected()
            val tab = ui.onNodeWithText(app.getString(title))
            tab.assertIsDisplayed().performClick().assertIsSelected()
            ui.onNodeWithText(app.getString(R.string.libscope_login, site.label)).assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.account_login)).assertIsDisplayed()
            val area = ui.onNodeWithTag("library-signed-out-area").getUnclippedBoundsInRoot()
            val prompt = ui.onNodeWithTag("library-sign-in-prompt").getUnclippedBoundsInRoot()
            if (prompt.bottom - prompt.top <= area.bottom - area.top) {
                val above = prompt.top - area.top
                val below = area.bottom - prompt.bottom
                check(kotlin.math.abs((above - below).value) < 1.1f)
            }
            val name = "library-${site.name.lowercase()}"
            ui.mainClock.advanceTimeBy(650L)
            captureOfflineReview(name)
            ui.runOnIdle { dark.value = true }
            ui.mainClock.advanceTimeBy(650L)
            captureOfflineReview("$name-dark")
            ui.runOnIdle { dark.value = false }
        }
        ui.onNodeWithText(app.getString(R.string.haru_local_device)).performClick()
        ui.onNodeWithText(app.getString(R.string.libscope_history)).assertIsSelected()
        ui.onNodeWithText("Offline history").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.storage_libraries)).performClick()
        ui.onNodeWithText("Offline library").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.storage_libraries)).assertIsSelected()
        ui.onNodeWithText(app.getString(R.string.libscope_downloads)).assertIsNotSelected()
        ui.mainClock.advanceTimeBy(650L)
        captureOfflineReview("library-local")
        for ((site, title) in choices) {
            // Restore the saved tab without a touch ripple on either control.
            scope(site).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
            scope(site).assertIsSelected()
            val restored = ui.onNodeWithText(app.getString(title)).assertIsSelected().assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.libscope_login, site.label)).assertIsDisplayed()
            val name = "library-${site.name.lowercase()}-restored"
            captureOfflineReview(name)
            ui.runOnIdle { dark.value = true }
            restored.assertIsSelected().assertIsDisplayed()
            captureOfflineReview("$name-dark")
            ui.runOnIdle { dark.value = false }
        }
    }

    @Test fun libraryKeepsEachTabWhenClosingLoginAndSwitchingSites() {
        check(app.packageName.endsWith(".nativedebug"))
        setLoginContent {
            MaterialTheme {
                com.hanestl.flule34.account.LibraryScopes(emptyMap<String, Any>(), { error("Unexpected video") },
                    { error("Unexpected settings") }, account = { site ->
                        // Do not depend on the test device having signed out of both sites.
                        com.hanestl.flule34.account.AccountLibraryContent(site, null) { _, _ -> error("Unexpected shelf") }
                    })
            }
        }
        val downloads = hasText(app.getString(R.string.libscope_downloads)) and hasClickAction()
        ui.onNode(downloads).performClick()
        val settings = hasContentDescription(app.getString(R.string.downloads_settings))
        awaitNode(settings)
        ui.onNode(settings).assertIsDisplayed()
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).assertDoesNotExist()
        val choices = listOf(Site.R34 to R.string.account_favorites, Site.HANIME to R.string.account_saved)
        for ((site, title) in choices) {
            ui.onNodeWithText(site.label).performClick()
            val tab = hasText(app.getString(title)) and hasClickAction()
            ui.onNode(tab).assertIsDisplayed().performClick()
            ui.onNode(tab).assertIsSelected()
            ui.onNodeWithText(app.getString(R.string.account_login)).performClick()
            val sheet = hasTestTag("signin-${site.name}")
            assertLoginSurface(site)
            ui.onAllNodes(hasSetTextAction()).assertCountEquals(if (site == Site.R34) 2 else 0)
            pressDialogBack(sheet)
            ui.waitUntil(5000) { ui.onAllNodes(sheet).fetchSemanticsNodes().isEmpty() }
            ui.onNode(tab).assertIsSelected()
        }
        ui.onNodeWithText(app.getString(R.string.haru_local_device)).performClick()
        ui.onNode(downloads).assertIsSelected()
        ui.onNode(settings).assertIsDisplayed()
        for ((site, title) in choices) {
            ui.onNodeWithText(site.label).performClick()
            ui.onNodeWithText(app.getString(title)).assertIsSelected()
        }
    }

    @Test fun settingsChildIgnoresRepeatedAndStaleTapsAndReturnsOneLevel() {
        var reportVersion = "1.0"
        val copied = mutableListOf<String>()
        lateinit var nav: androidx.navigation.NavHostController
        val about = SettingsGroup.About.route
        ui.setContent {
            OfflineReviewTheme {
                nav = rememberNavController()
                NavHost(nav, about, Modifier.fillMaxSize()) {
                    composable(about) { page ->
                        SettingsScreen(SettingsGroup.About, emptyMap<String, Any>()) { route ->
                            nav.openSettingsChild(page, route)
                        }
                    }
                    composable("help") { page ->
                        Section(R.string.support_help, { nav.closeSettingsPage(page) }) {
                            HelpScreen { nav.openSettingsChild(page, "diagnostics") }
                        }
                    }
                    composable("diagnostics") { page ->
                        DiagnosticReportPage(back = { nav.closeSettingsPage(page) }, load = {
                            listOf("App" to "HaRu $reportVersion", "Package" to "example.offline",
                                "Build" to "debug", "Device" to "Offline device", "Android" to "10 (SDK 29)",
                                "CPU ABI" to "arm64-v8a", "Channel" to "Stable")
                        }, copy = { copied.add(it) })
                    }
                    composable("privacy") { Text("Unexpected page") }
                }
            }
        }
        val help = ui.onNodeWithText(app.getString(R.string.support_help))
        help.performScrollTo().assertIsDisplayed()
        val origin = ui.runOnIdle { requireNotNull(nav.currentBackStackEntry) }
        help.performClick()
        val account = ui.onNodeWithText(app.getString(R.string.support_account_title)).assertIsDisplayed()
        val files = ui.onNodeWithText(app.getString(R.string.support_files_title))
        val playback = ui.onNodeWithText(app.getString(R.string.support_playback_title))
        check(account.getUnclippedBoundsInRoot().bottom < files.getUnclippedBoundsInRoot().top)
        check(files.getUnclippedBoundsInRoot().bottom < playback.getUnclippedBoundsInRoot().top)
        captureOfflineReview("settings-help")
        val header = ui.onNodeWithTag("section-header").getUnclippedBoundsInRoot()
        val feedback = ui.onNodeWithText(app.getString(R.string.support_feedback))
        feedback.assert(hasAnyAncestor(hasClickAction())).performScrollTo().assertIsDisplayed()
        check(ui.onNodeWithTag("section-header").getUnclippedBoundsInRoot() == header)
        captureOfflineReview("settings-help-actions")
        val helpPage = ui.runOnIdle {
            val page = requireNotNull(nav.currentBackStackEntry)
            nav.openSettingsChild(origin, "help")
            nav.openSettingsChild(origin, "privacy")
            check(nav.currentBackStackEntry === page)
            page
        }
        val diagnostics = ui.onNodeWithText(app.getString(R.string.support_diagnostics))
        diagnostics.performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { nav.openSettingsChild(helpPage, "diagnostics") }
        ui.onNodeWithText(app.getString(R.string.diag_privacy)).assertIsDisplayed()
        ui.onNodeWithText("HaRu 1.0").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.diag_export)).performScrollTo().assertHasClickAction()
        ui.onNodeWithText(app.getString(R.string.diag_clear)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.diag_privacy)).performScrollTo()
        captureOfflineReview("settings-diagnostics")
        ui.runOnIdle { reportVersion = "2.0" }
        ui.onNodeWithContentDescription(app.getString(R.string.account_refresh)).performClick()
        ui.onNodeWithText("HaRu 2.0").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.diag_copy)).performScrollTo().performClick()
        ui.onNodeWithText(app.getString(R.string.diag_copied)).assertIsDisplayed()
        ui.runOnIdle {
            check(copied.single() == "App: HaRu 2.0\nPackage: example.offline\nBuild: debug\n" +
                "Device: Offline device\nAndroid: 10 (SDK 29)\nCPU ABI: arm64-v8a\nChannel: Stable")
        }
        fun backAction() = requireNotNull(ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back))
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action)
        val closeReport = backAction()
        ui.runOnIdle { closeReport(); closeReport() }
        diagnostics.assertIsDisplayed()
        ui.runOnIdle { check(nav.currentBackStackEntry === helpPage) }
        val closeHelp = backAction()
        ui.runOnIdle { closeHelp(); closeHelp() }
        help.assertIsDisplayed()
        ui.runOnIdle { check(nav.currentBackStackEntry === origin) }
        help.performClick()
        ui.runOnIdle {
            val reopened = requireNotNull(nav.currentBackStackEntry)
            check(reopened !== helpPage && reopened.destination.route == "help")
            nav.closeSettingsPage(helpPage)
            check(nav.currentBackStackEntry === reopened)
        }
        ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
        ui.runOnIdle { check(nav.currentBackStackEntry === origin) }
    }

    @Test fun updateChannelIsSelectableDirectlyInAbout() {
        val channel = androidx.compose.runtime.mutableStateOf("unknown")
        val changes = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                SettingsScreen(SettingsGroup.About, mapOf("updateChannel" to channel.value),
                    selectChannel = { channel.value = it; changes.add(it) }) { error("Unexpected navigation") }
            }
        }
        ui.onNodeWithText(app.getString(R.string.support_privacy)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.haru_channel)).performScrollTo().assertIsDisplayed()
        val field = ui.onNodeWithContentDescription(app.getString(R.string.haru_channel))
        val menu = hasAnyAncestor(isPopup())
        val stable = ui.onNode(menu and hasText(app.getString(R.string.haru_stable)))
        val preview = ui.onNode(menu and hasText(app.getString(R.string.haru_preview_channel)))
        field.assertTextContains(app.getString(R.string.haru_stable)).performClick()
        stable.assertIsSelected().performClick()
        field.performClick()
        preview.assertIsNotSelected().performClick()
        field.assertTextContains(app.getString(R.string.haru_preview_channel)).performClick()
        preview.assertIsSelected().performClick()
        ui.runOnIdle { check(changes == listOf("prerelease")) }
        ui.onNodeWithText(app.getString(R.string.haru_update_source, updateSource)).performScrollTo().assertIsDisplayed()
        captureOfflineReview("settings-app-channel")
        field.performScrollTo().performClick()
        stable.performClick()
        field.assertTextContains(app.getString(R.string.haru_stable))
        ui.runOnIdle { check(changes == listOf("prerelease", "stable")) }
    }

    @Test fun settingsSectionsKeepHeaderFixedAndBackAvailable() {
        val selected = androidx.compose.runtime.mutableStateOf(SettingsGroup.Display)
        var returns = 0
        ui.setContent {
            OfflineReviewTheme {
                val group = selected.value
                androidx.compose.runtime.key(group) {
                    Section(group.title, { returns++ }) {
                        SettingsScreen(group, emptyMap<String, Any>()) { error("Unexpected navigation") }
                    }
                }
            }
        }
        val sections = listOf(
            Triple(SettingsGroup.Display, R.string.haru_language, R.string.haru_scope_order),
            Triple(SettingsGroup.Playback, R.string.haru_quality, R.string.haru_autoplay),
            Triple(SettingsGroup.Content, R.string.haru_default_orientation, R.string.haru_prefetch),
            Triple(SettingsGroup.Privacy, R.string.device_private_mode, R.string.support_privacy),
            Triple(SettingsGroup.About, R.string.haru_check, R.string.haru_channel),
        )
        sections.forEachIndexed { index, (group, first, last) ->
            ui.runOnIdle { selected.value = group }
            val header = ui.onNodeWithTag("section-header").assertHeightIsEqualTo(56.dp)
            val title = ui.onNodeWithText(app.getString(group.title)).assertIsDisplayed()
            val initial = title.getUnclippedBoundsInRoot()
            check(kotlin.math.abs((initial.left - header.getUnclippedBoundsInRoot().left).value - 72f) < 1.1f)
            val firstRow = ui.onNodeWithText(app.getString(first)).assertIsDisplayed()
            check(firstRow.getUnclippedBoundsInRoot().top >= header.getUnclippedBoundsInRoot().bottom)
            captureOfflineReview("settings-${group.name.lowercase()}")
            ui.onNodeWithText(app.getString(last)).performScrollTo().assertIsDisplayed()
            check(title.getUnclippedBoundsInRoot() == initial)
            if (firstRow.getUnclippedBoundsInRoot().top < header.getUnclippedBoundsInRoot().bottom) {
                captureOfflineReview("settings-${group.name.lowercase()}-scrolled")
            }
            ui.onNodeWithContentDescription(app.getString(R.string.haru_go_back)).performClick()
            ui.runOnIdle { check(returns == index + 1) }
        }
    }

    @Test fun settingsSwitchShowsOneAccessibleControlAndRespectsDisabledState() {
        val checked = androidx.compose.runtime.mutableStateOf(true)
        val enabled = androidx.compose.runtime.mutableStateOf(true)
        val changes = mutableListOf<Boolean>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.width(320.dp)) {
                    SettingsSwitch(R.string.haru_remember, checked.value, R.string.haru_remember_hint, enabled.value) {
                        changes.add(it)
                        checked.value = it
                    }
                }
            }
        }
        val control = ui.onNodeWithContentDescription(app.getString(R.string.haru_remember))
        ui.onNodeWithText(app.getString(R.string.haru_remember)).assertHasClickAction()
        control.assertIsOn().assertIsEnabled()
        ui.runOnIdle { check(changes.isEmpty()) }
        control.performClick().assertIsOff()
        control.assertIsOff()
        ui.runOnIdle { check(changes == listOf(false)); enabled.value = false }
        control.assertIsNotEnabled().performTouchInput { click() }
        ui.runOnIdle { check(changes == listOf(false)) }
    }

    @Test fun settingsDropdownMatchesFieldAndClosesOnValueChange() {
        val current = androidx.compose.runtime.mutableStateOf("a")
        val writes = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.wrapContentWidth().width(320.dp)) {
                    SettingsDropdown(R.string.haru_quality, mapOf("a" to "720p", "b" to "1080p"), current.value) {
                        writes.add(it)
                        current.value = it
                    }
                }
            }
        }
        val field = ui.onNodeWithContentDescription(app.getString(R.string.haru_quality))
        val menu = hasAnyAncestor(isPopup())
        val first = ui.onNode(hasText("720p") and menu)
        val second = ui.onNode(hasText("1080p") and menu)
        val bounds = field.getUnclippedBoundsInRoot()
        val width = bounds.right - bounds.left
        field.performClick()
        awaitNode(isPopup())
        first.assertIsDisplayed().assertIsSelected().assertWidthIsEqualTo(width)
        second.assertIsNotSelected()
        first.performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.runOnIdle { check(writes.isEmpty()) }
        field.performClick()
        awaitNode(isPopup())
        second.performClick()
        field.assertTextContains("1080p")
        ui.runOnIdle { check(writes == listOf("b")) }
        field.performClick()
        awaitNode(isPopup())
        second.assertIsSelected()
        ui.runOnIdle { current.value = "a" }
        ui.onNode(isPopup()).assertDoesNotExist()
        field.assertTextContains("720p")
        ui.runOnIdle { check(writes == listOf("b")) }
    }

    @Test fun unknownDisplayValuesShowEffectiveSelectionWithoutWritingDefaults() {
        val choices = mapOf("system" to "System", "other" to "Other")
        val writes = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                Column(Modifier.width(320.dp)) {
                    OutlinedChoice(R.string.haru_language, choices, "unsupported") { writes.add(it) }
                    DisplaySegments(R.string.haru_theme, mapOf("system" to "Default", "dark" to "Dark mode"),
                        "unsupported") { writes.add(it) }
                }
            }
        }
        val field = ui.onNodeWithContentDescription(app.getString(R.string.haru_language))
        field.assertTextContains("System").performClick()
        val menu = hasAnyAncestor(isPopup())
        ui.onNode(hasText("System") and menu).assertIsSelected().performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.onNodeWithText("Default").assertIsSelected().performClick()
        ui.runOnIdle { check(writes.isEmpty()) }
        ui.onNodeWithText("Dark mode").assertIsNotSelected().performClick()
        field.performClick()
        ui.onNode(hasText("Other") and menu).assertIsNotSelected().performClick()
        ui.runOnIdle { check(writes == listOf("dark", "other")) }
    }

    @Test fun playbackQualityMenuPreservesOrderAndWritesOnlyChangedChoices() {
        val writes = mutableListOf<String>()
        val selected = androidx.compose.runtime.mutableStateOf("1080p")
        ui.setContent {
            OfflineReviewTheme {
                SettingsDropdown(R.string.haru_quality, qualityOptions(), selected.value) {
                    selected.value = it
                    writes.add(it)
                }
            }
        }
        val field = ui.onNodeWithContentDescription(app.getString(R.string.haru_quality))
        val popup = hasAnyAncestor(isPopup())
        fun option(label: String) = ui.onNode(hasText(label) and popup)
        val highest = app.getString(R.string.haru_highest)
        val labels = listOf(highest, "2160p / 4K", "1080p", "720p", "480p", "360p")
        field.assertTextContains("1080p").performClick()
        val tops = labels.map { option(it).getUnclippedBoundsInRoot().top }
        check(tops.zipWithNext().all { (first, next) -> first < next })
        option("1080p").assertIsSelected().performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
        ui.runOnIdle { check(writes.isEmpty()) }
        field.performClick()
        option(highest).assertIsNotSelected().performClick()
        field.assertTextContains(highest).performClick()
        option(highest).assertIsSelected()
        option("2160p / 4K").performClick()
        field.assertTextContains("2160p / 4K")
        ui.runOnIdle { check(writes == listOf("auto", "2160p")) }
    }

    @Test fun unknownPlaybackPolicyDisplaysAutomaticWithoutChangingExplicitQuality() {
        val values = mapOf("quality" to "2160p", "networkPlaybackPolicy" to "unsupported")
        ui.setContent {
            OfflineReviewTheme {
                Section(SettingsGroup.Playback.title, { error("Unexpected back") }) {
                    SettingsScreen(SettingsGroup.Playback, values) { error("Unexpected navigation") }
                }
            }
        }
        ui.onNodeWithText("2160p / 4K").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.haru_auto_hint)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.haru_auto)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.haru_always_hint)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.haru_saver_hint)).assertDoesNotExist()
    }

    @Test fun playbackDefaultsAndCancelProgressRemoval() {
        check(app.packageName.endsWith(".nativedebug"))
        val history = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent { MaterialTheme {
            if (history.value) PrivacySubpage(PrivacyPage.HISTORY, emptyMap<String, Any>())
            else SettingsScreen(SettingsGroup.Playback, emptyMap<String, Any>()) {}
        } }
        ui.onNodeWithText("1080p").assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.haru_auto_hint)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(R.string.downloads_quality_title)).assertDoesNotExist()
        val progress = ui.onNodeWithContentDescription(app.getString(R.string.haru_remember))
        progress.assertDoesNotExist()
        ui.runOnIdle { history.value = true }
        progress.performScrollTo().assertIsOn().performClick()
        ui.onNodeWithText(app.getString(R.string.privacy_disable_hint)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.onNodeWithText(app.getString(R.string.privacy_disable_hint)).assertDoesNotExist()
        progress.assertIsOn()
    }

    @Test fun libraryDownloadSettingsReturnToDownloadsTab() {
        check(app.packageName.endsWith(".nativedebug"))
        ui.setContent { HaruRoot { site, _ -> Text("offline:${site.id}") } }
        val library = hasText(app.getString(R.string.haru_library)) and hasClickAction()
        awaitNode(library)
        ui.onNode(library).performClick()
        val local = hasText(app.getString(R.string.haru_local_device)) and hasClickAction()
        awaitNode(local)
        ui.onNode(local).performClick()
        val downloads = hasText(app.getString(R.string.libscope_downloads)) and hasClickAction()
        ui.onNode(downloads).performClick()
        val settings = hasContentDescription(app.getString(R.string.downloads_settings))
        awaitNode(settings)
        ui.onNode(settings).performClick()
        val limit = hasContentDescription(app.getString(R.string.downloads_concurrency))
        awaitNode(limit)
        ui.onNode(limit).performScrollTo().assertHasClickAction()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        awaitNode(settings)
        ui.onNode(downloads).assertIsSelected()
        ui.onNode(library).assertIsSelected()
    }

    @Test fun offlineDownloadRemovalRequiresConfirmationEvenForOneBulkRow() {
        val row = com.hanestl.flule34.downloads.Download("1", "test", Video(Site.R34, "1", "Sample", ""),
            "720p", "sample.mp4", "complete", 100, 100, "offline", "")
        val bulk = com.hanestl.flule34.downloads.DownloadRemoval(listOf(row), bulk = true)
        val request = androidx.compose.runtime.mutableStateOf<com.hanestl.flule34.downloads.DownloadRemoval?>(bulk)
        val recorded = mutableListOf<com.hanestl.flule34.downloads.DeleteMode>()
        ui.setContent {
            MaterialTheme {
                request.value?.let { selection ->
                    com.hanestl.flule34.downloads.DeleteDialog(selection, { request.value = null }) {
                        recorded.add(it)
                        request.value = null
                    }
                }
            }
        }
        fun label(id: Int) = ui.onNodeWithText(app.getString(id))
        awaitNode(hasText(app.getString(R.string.downloads_cleanup)))
        label(R.string.downloads_records).assertIsDisplayed()
        label(R.string.downloads_files).performClick()
        label(R.string.downloads_confirm).assertIsDisplayed()
        label(android.R.string.cancel).performClick()
        ui.runOnIdle { check(recorded.isEmpty() && request.value == null); request.value = bulk }
        awaitNode(hasText(app.getString(R.string.downloads_cleanup)))
        label(R.string.downloads_cleanup).performClick()
        ui.runOnIdle { check(recorded.isEmpty()) }
        label(R.string.downloads_confirm_action).performClick()
        ui.runOnIdle {
            check(recorded == listOf(com.hanestl.flule34.downloads.DeleteMode.INVALID))
            request.value = bulk.copy(bulk = false, file = com.hanestl.flule34.downloads.DownloadFileStatus.INVALID)
        }
        label(R.string.downloads_invalid_title).assertIsDisplayed()
        label(R.string.downloads_one_file).assertDoesNotExist()
        label(android.R.string.cancel).performClick()
        ui.runOnIdle { request.value = bulk.copy(bulk = false, file = com.hanestl.flule34.downloads.DownloadFileStatus.VALID) }
        label(R.string.downloads_one_file).assertIsDisplayed()
        label(R.string.downloads_only_record).performClick()
        ui.runOnIdle { check(recorded.map { it.name } == listOf("INVALID", "RECORDS")) }
    }

    @Test fun offlineDownloadCardShowsOnlyApplicableActions() {
        val base = com.hanestl.flule34.downloads.Download("1", "offline", Video(Site.R34, "1", "Sample", ""),
            "720p", "sample.mp4", "running", 131072, 262144, "offline", "")
        val row = androidx.compose.runtime.mutableStateOf(base)
        val busy = androidx.compose.runtime.mutableStateOf(false)
        val status = androidx.compose.runtime.mutableStateOf<com.hanestl.flule34.downloads.DownloadFileStatus?>(null)
        val calls = mutableListOf<String>()
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.downloads.DownloadCard(row.value, status.value, true,
                    { calls.add("detail") }, { calls.add("remove") }, { calls.add("pause") },
                    { calls.add("check") }, { calls.add(if (it) "copy" else "retry") }, { calls.add("play:$it") }, busy = busy.value)
            }
        }
        fun action(id: Int) = ui.onNodeWithContentDescription(app.getString(id))
        ui.onNodeWithText("720p").assertIsDisplayed()
        val quality = ui.onNodeWithText("720p").fetchSemanticsNode().boundsInRoot
        val title = ui.onNodeWithText("Sample").fetchSemanticsNode().boundsInRoot
        val pause = action(R.string.downloads_pause).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        check(quality.bottom <= title.top && title.bottom <= pause.top)
        captureOfflineReview("download-running")
        ui.onNodeWithText("Sample").performClick()
        action(R.string.downloads_pause).performClick()
        ui.runOnIdle { busy.value = true }
        action(R.string.downloads_pause).assertDoesNotExist()
        action(R.string.downloads_delete).assertDoesNotExist()
        ui.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        ui.runOnIdle { busy.value = false; row.value = base.copy(state = "paused") }
        action(R.string.downloads_pause).assertDoesNotExist()
        captureOfflineReview("download-paused")
        action(R.string.downloads_resume).performClick()
        ui.runOnIdle { row.value = base.copy(state = "failed", error = "network") }
        captureOfflineReview("download-failed")
        action(R.string.downloads_retry).performClick()
        ui.runOnIdle { row.value = base.copy(state = "complete") }
        action(R.string.downloads_play).assertDoesNotExist()
        ui.runOnIdle { status.value = com.hanestl.flule34.downloads.DownloadFileStatus.INVALID }
        action(R.string.downloads_play).assertDoesNotExist()
        action(R.string.downloads_retry).assertIsDisplayed()
        ui.runOnIdle { status.value = com.hanestl.flule34.downloads.DownloadFileStatus.UNAVAILABLE }
        action(R.string.downloads_recheck).performClick()
        val again = app.getString(R.string.downloads_again)
        ui.onNodeWithText(again).performClick()
        ui.onNodeWithText(app.getString(R.string.downloads_again_hint)).assertIsDisplayed()
        ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
        ui.runOnIdle { check(calls.last() == "check") }
        ui.onNodeWithText(again).performClick()
        ui.onNode(hasText(again) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        ui.runOnIdle { status.value = com.hanestl.flule34.downloads.DownloadFileStatus.VALID }
        action(R.string.downloads_retry).assertDoesNotExist()
        captureOfflineReview("download-complete")
        action(R.string.downloads_play).performClick()
        action(R.string.downloads_external).performClick()
        action(R.string.downloads_delete).assertIsDisplayed()
        ui.runOnIdle { check(calls == listOf("detail", "pause", "retry", "retry", "check", "copy", "play:false", "play:true")) }
    }

    @Test fun profileDownloadsAndBack() {
        check(app.packageName.endsWith(".nativedebug"))
        ui.setContent { HaruRoot { site, _ -> Text("offline:${site.id}") } }
        val profile = hasText(app.getString(R.string.haru_profile)) and hasClickAction()
        awaitNode(profile)
        ui.onNode(profile).performClick()
        val downloads = hasText(app.getString(R.string.downloads_settings)) and hasClickAction()
        awaitNode(downloads)
        ui.onNode(downloads).performScrollTo().performClick()
        val back = hasContentDescription(app.getString(R.string.haru_go_back))
        awaitNode(back)
        ui.onNodeWithText(app.getString(R.string.downloads_settings)).assertIsDisplayed()
        val quality = hasContentDescription(app.getString(R.string.downloads_quality_title))
        awaitNode(quality)
        ui.onNode(quality).assertIsDisplayed().performClick()
        ui.onNodeWithText("2160p / 4K").assertIsDisplayed()
        pressPopupBack()
        ui.onNodeWithText(app.getString(R.string.downloads_notifications)).performScrollTo().assertHasClickAction()
        ui.onNode(back).performClick()
        awaitNode(downloads)
        ui.onNode(profile).assertIsSelected()
    }

    @Test fun gridReturnsToTopOnlyBeyondOneViewport() {
        ui.setContent {
            MaterialTheme {
                TopLazyGrid(androidx.compose.foundation.lazy.grid.GridCells.Fixed(2), Modifier.height(240.dp)) {
                    items(100) { Text("Cell $it", Modifier.fillMaxWidth().height(60.dp)) }
                }
            }
        }
        val top = ui.onNodeWithContentDescription(app.getString(R.string.feed_top))
        val grid = ui.onNode(hasScrollToIndexAction())
        grid.performScrollToIndex(4)
        top.assertDoesNotExist()
        grid.performScrollToIndex(40)
        top.assertIsDisplayed().performClick()
        ui.onNodeWithText("Cell 0").assertIsDisplayed()
        top.assertDoesNotExist()
    }

    @Test fun hanimeFailedCommentsRetryToEmptyWithoutMovingLogin() = failedComments(Site.HANIME)

    @Test fun ruleFailedActionsRetryToEmptyWithoutMovingLogin() = failedComments(Site.R34)

    private fun failedComments(site: Site) {
        check(app.packageName.endsWith(".nativedebug"))
        val sample = Video(site, "42", "Offline", "")
        var attempts = 0
        val ready = androidx.compose.runtime.mutableStateOf(false)
        ui.setContent {
            OfflineReviewTheme {
                val pending = rememberTasks()
                val retry = { pending.launchTask {
                    if (++attempts == 1) error("offline")
                    ready.value = true
                } }
                androidx.compose.runtime.LaunchedEffect(Unit) { if (site == Site.R34) retry() }
                com.hanestl.flule34.account.Comments(accountApi(site), sample,
                    if (ready.value) emptyList() else null, androidx.compose.foundation.lazy.rememberLazyListState(),
                    pendingActions = pending.takeIf { site == Site.R34 && !ready.value }, retryActions = retry,
                    sessionActive = { false }) {
                    check(site == Site.HANIME)
                    if (++attempts == 1) error("offline")
                    emptyList()
                }
            }
        }
        val retry = hasText(app.getString(R.string.discussion_retry))
        val empty = hasText(app.getString(R.string.discussion_empty))
        val login = hasText(app.getString(R.string.discussion_login, site.label))
        awaitNode(retry)
        ui.onNode(empty).assertDoesNotExist()
        val bottom = ui.onNode(login).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        val button = ui.onNode(retry).assertIsDisplayed()
        check(button.fetchSemanticsNode().boundsInRoot.bottom < bottom)
        val prefix = if (site == Site.R34) "r34" else "hanime"
        captureOfflineReview("$prefix-comments-retry")
        button.performClick()
        awaitNode(empty)
        ui.onNode(retry).assertDoesNotExist()
        ui.onNode(empty).assertIsDisplayed()
        check(ui.onNode(login).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top == bottom)
        captureOfflineReview("$prefix-comments-empty")
        ui.runOnIdle { check(attempts == 2) }
    }

    private fun viewReplies(count: Int) = app.resources.getQuantityString(R.plurals.account_replies, count, count)

    @Test fun sameReplyRefocusesAfterBlurAndReturningFromIntro() {
        val video = Video(Site.HANIME, "42", "Offline", "")
        val root = com.hanestl.flule34.account.Comment("7", "Parent", "First comment", "", "", replies = 1)
        val child = root.copy(id = "8", author = "Guest", text = "Nested comment", replies = 0)
        val data = Detail(video, emptyList())
        val rows = listOf(root)
        val requests = mutableListOf<String?>()
        ui.setContent {
            OfflineReviewTheme {
                val overview = androidx.compose.foundation.lazy.rememberLazyListState()
                DetailBody(data, overview, comments = { discussion ->
                    com.hanestl.flule34.account.Comments(accountApi(video.site), video, rows, discussion,
                        owner = "offline", sessionActive = { true }) { parent ->
                        requests.add(parent)
                        listOf(child)
                    }
                }) { Text("Offline intro") }
            }
        }
        val comments = ui.onNodeWithText(app.getString(R.string.account_comments))
        val reply = app.getString(R.string.account_reply)
        val field = ui.onNode(hasSetTextAction())
        fun tapComment(text: String) {
            // The IME resizes the pager and can clip the list. Keep focus until the
            // tap; scrolling to the comment would itself trigger a blur.
            val view = field.hostView()
            val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
            ui.runOnIdle { androidx.core.view.WindowCompat.getInsetsController(ui.activity.window, view).hide(ime) }
            ui.waitUntil(5000) {
                ui.runOnUiThread { androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(ime) == false }
            }
            field.assertIsFocused()
            ui.onNodeWithText(text).assertIsDisplayed().performTouchInput { click() }
            field.assertIsNotFocused()
        }
        comments.performClick()
        awaitNode(hasText(root.text))
        ui.onNodeWithText(reply).performClick()
        field.assertIsFocused().performTextInput("Offline draft")
        tapComment(root.text)
        ui.onNodeWithText(reply).performClick()
        field.assertIsFocused().assertTextContains("Offline draft")
        tapComment(root.text)
        ui.onNodeWithText(viewReplies(1)).performClick()
        awaitNode(hasText(child.text))
        ui.onAllNodesWithText(reply)[1].performScrollTo().performClick()
        field.assertIsFocused().assertTextContains("Offline draft")
        ui.onNodeWithText(app.getString(R.string.vdetail_intro)).performClick()
        ui.onNodeWithText("Offline intro").assertIsDisplayed()
        comments.performClick()
        field.assertIsNotFocused().assertTextContains("Offline draft")
        ui.onNodeWithText("$reply ${child.author}").assertIsDisplayed()
        ui.onAllNodesWithText(reply)[1].performScrollTo().performClick()
        field.assertIsFocused().assertTextContains("Offline draft")
        tapComment(child.text)
        captureOfflineReview("detail-reply-restored")
        ui.runOnIdle { check(requests == listOf(root.id)) }
    }

    @Test fun restoredReplyKeepsItsTargetUntilExplicitlyCancelled() {
        val video = Video(Site.HANIME, "42", "Offline", "")
        val parent = com.hanestl.flule34.account.Comment("7", "Parent", "Root", "", "", replies = 1)
        val child = parent.copy(id = "8", author = "Guest", text = "Nested", replies = 0)
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(ui)
        var requests = 0
        restoration.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.Comments(accountApi(video.site), video, listOf(parent),
                    androidx.compose.foundation.lazy.rememberLazyListState(), owner = "offline",
                    sessionActive = { true }) { id ->
                    check(id == parent.id)
                    requests++
                    listOf(child)
                }
            }
        }
        ui.onNodeWithText(viewReplies(1)).performClick()
        awaitNode(hasText(child.text))
        val reply = app.getString(R.string.account_reply)
        ui.onAllNodesWithText(reply)[1].performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("Offline draft")
        ui.onNodeWithText(parent.text).performTouchInput { click() }
        restoration.emulateSavedInstanceStateRestore()
        field.assertTextContains("Offline draft").assertIsNotFocused()
        val destination = ui.onNodeWithText("$reply ${child.author}")
        destination.assertIsDisplayed()
        val cancel = ui.onNodeWithContentDescription(app.getString(R.string.discussion_cancel_reply))
        cancel.performClick()
        restoration.emulateSavedInstanceStateRestore()
        field.assertTextContains("Offline draft")
        destination.assertDoesNotExist()
        cancel.assertDoesNotExist()
        ui.runOnIdle { check(requests == 1) }
    }

    @Test fun commentDraftSurvivesCancelButNotAnAccountOrVideoChange() {
        val owner = androidx.compose.runtime.mutableStateOf<String?>("first")
        val video = androidx.compose.runtime.mutableStateOf(Video(Site.HANIME, "42", "Offline", ""))
        val rows = listOf(com.hanestl.flule34.account.Comment("7", "Guest", "Offline comment", "", ""))
        ui.setContent {
            OfflineReviewTheme {
                val item = video.value
                com.hanestl.flule34.account.Comments(accountApi(item.site), item, rows,
                    androidx.compose.foundation.lazy.rememberLazyListState(), owner = owner.value,
                    sessionActive = { owner.value != null }) { error("Unexpected comment request") }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        val cancel = ui.onNodeWithContentDescription(app.getString(R.string.discussion_cancel_reply))
        val reply = ui.onNodeWithText(app.getString(R.string.account_reply))
        val send = ui.onNodeWithContentDescription(app.getString(R.string.account_send))
        ui.onNodeWithText(app.getString(R.string.discussion_comment_hint), useUnmergedTree = true).assertIsDisplayed()
        reply.performClick()
        ui.onNodeWithText(app.getString(R.string.discussion_reply_hint), useUnmergedTree = true).assertIsDisplayed()
        field.performTextInput("Offline draft")
        field.assertIsFocused()
        ui.onNodeWithText("Offline comment").performTouchInput { click() }
        field.assertIsNotFocused().assertTextContains("Offline draft")
        cancel.assertIsDisplayed()
        field.performClick().assertIsFocused()
        cancel.performClick()
        field.assertIsNotFocused().assertTextContains("Offline draft")
        reply.performClick()
        cancel.assertExists()
        ui.runOnIdle { owner.value = "second" }
        cancel.assertDoesNotExist()
        ui.onNodeWithText("Offline draft").assertDoesNotExist()
        send.assertIsNotEnabled()
        field.performTextInput("Second draft")
        ui.runOnIdle { video.value = video.value.copy(id = "43") }
        send.assertIsNotEnabled()
        field.performTextInput("Same id on another site")
        ui.runOnIdle { video.value = video.value.copy(site = Site.R34) }
        send.assertIsNotEnabled()
        field.performClick().performTextInput("Rule draft")
        ui.onNodeWithText("Offline comment").performTouchInput { click() }
        field.assertIsNotFocused().assertTextContains("Rule draft")
        ui.runOnIdle { owner.value = null }
        field.assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.discussion_login, Site.R34.label)).assertIsDisplayed()
    }

    @Test fun loadingRepliesDoNotBlockAnotherThread() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val calls = mutableListOf<String?>()
        val rows = (1..2).map { com.hanestl.flule34.account.Comment("$it", "Guest $it", "Root $it", "", "", replies = it) }
        ui.setContent {
            OfflineReviewTheme {
                com.hanestl.flule34.account.Comments(accountApi(Site.HANIME), Video(Site.HANIME, "42", "Offline", ""),
                    rows, androidx.compose.foundation.lazy.rememberLazyListState()) { id ->
                    calls.add(id)
                    if (id == "1") gate.await()
                    listOf(rows.first().copy(id = "child-$id", text = "Reply $id", replies = 0))
                }
            }
        }
        ui.onNodeWithText(viewReplies(1)).performClick()
        ui.onNodeWithText(viewReplies(2)).assertIsEnabled().performClick()
        awaitNode(hasText("Reply 2"))
        ui.onNodeWithText("Reply 1").assertDoesNotExist()
        gate.complete(Unit)
        awaitNode(hasText("Reply 1"))
        ui.runOnIdle { check(calls == listOf("1", "2")) }
        captureOfflineReview("hanime-parallel-replies")
    }

    @Test fun r34CommentsKeepLoginVisibleOnScroll() = signedOutComments(Site.R34)

    @Test fun hanimeCommentsExpandRepliesAndOpenOnlyHanimeLogin() = signedOutComments(Site.HANIME)

    private fun signedOutComments(site: Site) {
        check(app.packageName.endsWith(".nativedebug"))
        val sample = Video(site, "42", "Offline", "")
        val comments = List(30) { i ->
            com.hanestl.flule34.account.Comment("$i", "Guest $i", "Comment $i", "Today", "",
                replies = if (i == 0) 1 else 0, likes = if (i == 0) 12 else 0)
        }
        val loads = mutableListOf<String?>()
        setLoginContent {
            MaterialTheme {
                com.hanestl.flule34.account.Comments(accountApi(site), sample,
                    if (site == Site.HANIME) null else comments, androidx.compose.foundation.lazy.rememberLazyListState(),
                    sessionActive = { false }) { parent ->
                    loads.add(parent)
                    if (parent == null) comments else listOf(comments[1].copy(text = "Nested reply", id = "100"))
                }
            }
        }
        awaitNode(hasText("Comment 0"))
        ui.onAllNodesWithTag("site-avatar-fallback", useUnmergedTree = true)[0]
            .assertIsDisplayed().assertWidthIsEqualTo(32.dp).assertHeightIsEqualTo(32.dp)
        val prompt = hasText(app.getString(R.string.discussion_login, site.label))
        val bottom = ui.onNode(prompt).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        if (site == Site.HANIME) {
            ui.onAllNodesWithText("0").assertCountEquals(0)
            ui.onNodeWithText("12").assertIsDisplayed()
            ui.onNodeWithText(viewReplies(1)).performClick()
            awaitNode(hasText("Nested reply"))
            ui.onNodeWithText(app.getString(R.string.account_collapse)).performClick()
            ui.onNodeWithText("Nested reply").assertDoesNotExist()
            ui.onNodeWithText(viewReplies(1)).performClick()
            awaitNode(hasText("Nested reply"))
            captureOfflineReview("hanime-replies-reopened")
            ui.onNodeWithText(app.getString(R.string.account_collapse)).performClick()
            ui.runOnIdle { check(loads == listOf(null, "0")) }
        } else ui.runOnIdle { check(loads.isEmpty()) }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(29)
        ui.onNodeWithText("Comment 29").assertIsDisplayed()
        check(ui.onNode(prompt).fetchSemanticsNode().boundsInRoot.top == bottom)
        ui.onNode(prompt).performClick()
        val sheet = hasTestTag("signin-${site.name}")
        assertLoginSurface(site)
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(if (site == Site.R34) 2 else 0)
        pressDialogBack(sheet)
        ui.waitUntil(5000) { ui.onAllNodes(sheet).fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Comment 29").assertIsDisplayed()
    }

    @Test fun inlineLongPressRestoresRateAndDoubleTapTogglesPlayback() {
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val file = File.createTempFile("ui-gestures-", ".wav", app.cacheDir)
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Offline gestures", file.toURI().toString())
        val data = Detail(video, listOf(Stream(file.path, "720p")))
        val handle = com.hanestl.flule34.player.PlaybackPauseHandle()
        try {
            silentWav(file)
            ui.setContent {
                MaterialTheme { com.hanestl.flule34.player.VideoPlayer(data, pauseHandle = handle) }
            }
            val surface = ui.onNodeWithTag("inline-gestures")
            awaitNode(hasContentDescription(app.getString(R.string.player_seek)) and isEnabled())
            val player = ui.runOnIdle { requireNotNull(handle.current) }
            ui.runOnIdle { player.setPlaybackSpeed(1.25f); player.play() }
            ui.waitUntil(5_000) { ui.runOnUiThread { player.isPlaying && player.playbackParameters.speed == 1.25f } }
            surface.performTouchInput { down(center) }
            try {
                ui.mainClock.advanceTimeBy(1_100L)
                ui.runOnIdle { check(player.playbackParameters.speed == 2f) { "Long press did not activate 2x" } }
            } finally {
                surface.performTouchInput { advanceEventTime(1_100L); up() }
            }
            ui.runOnIdle { check(player.isPlaying && player.playbackParameters.speed == 1.25f) }
            surface.performTouchInput { doubleClick() }
            ui.runOnIdle { check(!player.playWhenReady) { "Double tap did not pause" } }
            surface.performTouchInput { doubleClick() }
            ui.waitUntil(5_000) { ui.runOnUiThread { player.isPlaying && player.playbackParameters.speed == 1.25f } }
        } finally {
            ui.runOnIdle { handle.pause() }
            file.delete()
        }
    }

    @Test fun landscapeRetainsSeekAndRestoresPortrait() {
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val file = File.createTempFile("ui-landscape-", ".wav", app.cacheDir)
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Offline landscape", file.toURI().toString())
        val data = Detail(video, listOf(Stream(file.path, "720p")))
        val orientation = app.prefs.getString("fullscreenOrientation", null)
        val autoplay = app.prefs.all["autoplay"] as? Boolean
        val previous = ui.activity.requestedOrientation
        val portrait = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        fun button(id: Int) = hasContentDescription(app.getString(id))
        val full = button(R.string.player_full)
        val seek = button(R.string.player_seek)
        val landscape = hasTestTag("fullscreen-gestures")
        fun progress() = ui.onNode(seek).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        try {
            silentWav(file)
            app.prefs.edit().putString("fullscreenOrientation", "landscape").putBoolean("autoplay", false).apply()
            ui.activityRule.scenario.onActivity { it.requestedOrientation = portrait }
            ui.waitUntil(10_000) { app.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT }
            ui.setContent { MaterialTheme { com.hanestl.flule34.player.VideoPlayer(data) } }
            awaitNode(hasTestTag("inline-gestures"))
            awaitNode(seek and isEnabled())
            // Pause does not pin the controls. Exercise the same reveal path as a user.
            ui.mainClock.advanceTimeBy(3_200)
            ui.onNode(seek).assertDoesNotExist()
            ui.onNodeWithTag("inline-gestures").performTouchInput { click() }
            awaitNode(seek and isEnabled())
            val target = progress().range.endInclusive * .4f
            check(target > 0f)
            ui.onNode(seek).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(target) }
            ui.waitUntil(5000) { kotlin.math.abs(progress().current - target) < 100f }
            ui.onNode(full).performClick()
            awaitNode(landscape)
            ui.waitUntil(10_000) {
                val box = ui.onNode(landscape).fetchSemanticsNode().boundsInRoot
                box.width > box.height && app.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            }
            ui.onNode(landscape).performTouchInput { click() }
            awaitNode(button(R.string.player_exit))
            val window = ui.onNode(landscape).fetchSemanticsNode().boundsInRoot
            val controls = listOf(R.string.player_exit, R.string.player_lock, R.string.player_play,
                R.string.player_seek, R.string.player_quality, R.string.player_speed)
            val bounds = controls.map { id ->
                val rect = ui.onNode(button(id)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                check(rect.width > 0 && rect.height > 0 && rect.left >= window.left && rect.right <= window.right &&
                    rect.top >= window.top && rect.bottom <= window.bottom) { "Control $id outside $window: $rect" }
                rect
            }
            check(bounds.drop(2).zipWithNext().all { (a, b) -> a.right <= b.left + 1f }) { "Overlapping controls: $bounds" }
            check(kotlin.math.abs(progress().current - target) < 100f)
            if (InstrumentationRegistry.getArguments().getString("haruCapturePlayer") == "true") {
                val image = ui.onNode(landscape).captureToImage().asAndroidBitmap()
                File(app.getExternalFilesDir(null), "landscape-review.png").outputStream().use { stream ->
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream))
                }
            }
            ui.onNode(button(R.string.player_exit)).performClick()
            awaitNode(full)
            ui.waitUntil(10_000) { app.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT }
            ui.runOnIdle { check(ui.activity.requestedOrientation == portrait) }
            check(kotlin.math.abs(progress().current - target) < 100f)
        } finally {
            ui.activityRule.scenario.onActivity { it.requestedOrientation = previous }
            app.prefs.edit().putString("fullscreenOrientation", orientation).apply {
                if (autoplay == null) remove("autoplay") else putBoolean("autoplay", autoplay)
            }.apply()
            file.delete()
        }
    }

    @Test fun fullscreenLockAndBackRestoreInlinePlayback() {
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val file = File.createTempFile("ui-fullscreen-", ".wav", app.cacheDir)
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Offline player", file.toURI().toString())
        val data = Detail(video, listOf(Stream(file.path, "720p")))
        val orientation = app.prefs.getString("fullscreenOrientation", null)
        val autoplay = app.prefs.all["autoplay"] as? Boolean
        var returned = false
        try {
            silentWav(file)
            app.prefs.edit().putString("fullscreenOrientation", "device").putBoolean("autoplay", false).apply()
            ui.setContent {
                MaterialTheme {
                    com.hanestl.flule34.player.VideoPlayer(data, onBack = { returned = true })
                }
            }
            fun button(id: Int) = hasContentDescription(app.getString(id))
            val full = button(R.string.player_full)
            val lock = button(R.string.player_lock)
            val unlock = button(R.string.player_unlock)
            val exit = button(R.string.player_exit)
            val fullscreen = hasTestTag("fullscreen-gestures")
            awaitNode(full)
            ui.onNode(lock).assertDoesNotExist()
            ui.onNode(button(R.string.queue_one)).assertDoesNotExist()
            ui.onNode(full).performClick()
            awaitNode(fullscreen)
            ui.onNode(exit).assertDoesNotExist()
            ui.onNode(fullscreen).performTouchInput { click() }
            awaitNode(lock)
            ui.onNodeWithText(video.title).assertIsDisplayed()
            ui.onNode(lock).performClick()
            ui.onNode(unlock).assertIsDisplayed()
            ui.onNode(exit).assertDoesNotExist()
            ui.onNode(button(R.string.player_play)).assertDoesNotExist()
            ui.onNode(unlock).performClick()
            ui.onNode(exit).assertIsDisplayed().performClick()
            awaitNode(full)
            ui.onNode(lock).assertDoesNotExist()
            ui.onNode(full).performClick()
            awaitNode(fullscreen)
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            awaitNode(full)
            ui.onNode(button(R.string.player_play)).assertIsDisplayed()
            ui.runOnIdle { check(!returned) }
            ui.onNode(button(R.string.haru_go_back)).performClick()
            ui.runOnIdle { check(returned) }
        } finally {
            app.prefs.edit().putString("fullscreenOrientation", orientation).apply {
                if (autoplay == null) remove("autoplay") else putBoolean("autoplay", autoplay)
            }.apply()
            file.delete()
        }
    }

    @Test fun draftExpandsOnFocusAndKeepsTextWhenLeavingComments() {
        val draft = androidx.compose.runtime.mutableStateOf("One\nTwo\nThree\nFour\nFive")
        val replying = androidx.compose.runtime.mutableStateOf(false)
        val player = com.hanestl.flule34.player.PlayerCollapseState(96f)
        ui.setContent {
            OfflineReviewTheme {
                val focus = androidx.compose.ui.platform.LocalFocusManager.current
                androidx.compose.runtime.CompositionLocalProvider(LocalCommentPlayer provides player) {
                    Column(Modifier.fillMaxWidth()) {
                        androidx.compose.material3.TextButton(onClick = { focus.clearFocus() }) { Text("Blur") }
                        com.hanestl.flule34.account.CommentDraftField(draft.value, { draft.value = it },
                            replying.value, true, Modifier.fillMaxWidth())
                    }
                }
            }
        }
        val field = ui.onNode(hasSetTextAction())
        fun draftHeight() = field.getUnclippedBoundsInRoot().let { it.bottom - it.top }
        val compact = draftHeight()
        field.performClick().assertIsFocused()
        ui.runOnIdle { check(player.composingComment) }
        val expanded = draftHeight()
        check(expanded > compact)
        ui.onNodeWithText("Blur").performClick()
        field.assertIsNotFocused().assertTextContains(draft.value)
        check(draftHeight() == compact)
        ui.runOnIdle { check(!player.composingComment); replying.value = true }
        check(draftHeight() == expanded)
        captureOfflineReview("comment-reply-draft")
    }

    @Test fun pausedPlayerFoldsOnScrollAndReopens() {
        check(app.packageName.endsWith(".nativedebug"))
        runBlocking { withTimeout(10_000) { app.ready.first { it } } }
        val file = File.createTempFile("ui-playback-", ".wav", app.cacheDir)
        val video = Video(Site.R34, UUID.randomUUID().toString(), "Test", file.toURI().toString())
        val data = Detail(video, listOf(Stream(file.path, "720p")))
        val original = app.prefs.getBoolean("autoplay", false)
        try {
            silentWav(file)
            app.prefs.edit().putBoolean("autoplay", false).apply()
            ui.setContent {
                MaterialTheme {
                    val overview = androidx.compose.foundation.lazy.rememberLazyListState()
                    DetailBody(data, overview, comments = { discussion ->
                        TopLazyColumn(state = discussion) {
                            items(30) { Text("Reply $it", Modifier.fillMaxWidth().height(60.dp)) }
                        }
                    }) {
                        TopLazyColumn(Modifier.testTag("paused-overview"), state = overview) {
                            items(100) { Text("Row $it", Modifier.fillMaxWidth().height(60.dp)) }
                        }
                    }
                }
            }
            val play = hasContentDescription(app.getString(R.string.player_play))
            awaitNode(play)
            val viewport = ui.onNodeWithTag("detail-player-viewport")
            fun height() = viewport.getUnclippedBoundsInRoot().let { it.bottom - it.top }
            val full = height()
            val list = ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("paused-overview")))
            list.performTouchInput { swipe(center, center.copy(y = center.y - 80.dp.toPx()), 400) }
            check(height() > 0.dp && height() < full)
            list.performTouchInput { swipeUp(durationMillis = 500) }
            check(height() == 0.dp)
            ui.onNodeWithText(app.getString(R.string.account_comments)).performClick()
            ui.onNodeWithText("Reply 0").assertIsDisplayed()
            check(height() == 0.dp)
            captureOfflineReview("paused-comments-folded")
            ui.onNodeWithText(app.getString(R.string.vdetail_intro)).performClick()
            list.performScrollToIndex(0)
            check(height() == 0.dp)
            list.performTouchInput { swipeDown(durationMillis = 500) }
            check(height() == full)
            list.performScrollToIndex(70)
            ui.onNodeWithContentDescription(app.getString(R.string.feed_top)).assertIsDisplayed().performClick()
            ui.onNodeWithText("Row 0").assertIsDisplayed()
            check(height() == full)
        } finally {
            app.prefs.edit().putBoolean("autoplay", original).apply()
            file.delete()
        }
    }
}
