package com.hanestl.flule34.storage

import android.database.sqlite.SQLiteDatabase
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.R
import com.hanestl.flule34.SAVE_VISITS
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.translate.Options
import com.hanestl.flule34.translate.Translations
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalShelfScreenTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
    private val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var store: LocalStore

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        private lateinit var file: File
        private lateinit var original: Options

        override fun before() {
            file = File.createTempFile("local-shelves-", ".sqlite", app.cacheDir)
            store = LocalStore(app, file.absolutePath)
            val options = Translations.get(app).options
            original = options.value
            options.value = original.copy(automatic = emptySet())
        }

        override fun after() {
            Translations.get(app).options.value = original
            store.close()
            SQLiteDatabase.deleteDatabase(file)
        }
    }).around(ui)

    private fun start(shelf: LocalShelf, onVideo: (Video) -> Unit = { error("Unexpected playback") }) {
        ui.setContent {
            MaterialTheme { LocalShelfScreen(shelf, onVideo, store) }
        }
    }

    private fun awaitText(value: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun filter(label: Int) {
        ui.onNodeWithContentDescription(app.getString(R.string.shelves_status)).performClick()
        ui.onNode(hasText(app.getString(label)) and hasAnyAncestor(isPopup())).performClick()
    }

    private fun manage(label: Int) {
        ui.onNodeWithText(app.getString(R.string.shelves_manage)).performClick()
        ui.onNode(hasText(app.getString(label)) and hasAnyAncestor(isPopup())).performClick()
    }

    @Test fun libraryShowsCenteredHistoryPromptWithoutEmptyToolbars() {
        val state = app.getSharedPreferences("test-empty-history-tab", android.content.Context.MODE_PRIVATE)
        try {
            state.edit().clear().apply()
            ui.setContent {
                MaterialTheme {
                    com.hanestl.flule34.account.LibraryScopes(emptyMap<String, Any>(), {}, {},
                        shelf = { shelf, _ -> if (shelf == LocalShelf.BROWSE) EmptyHistory(state) },
                        account = {}, library = { _, _ -> }, downloads = {})
                }
            }
            val enable = ui.onNodeWithText(app.getString(R.string.empty_history_enable)).assertIsDisplayed()
            ui.onNode(hasSetTextAction()).assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.shelves_manage)).assertDoesNotExist()
            val hint = ui.onNodeWithText(app.getString(R.string.empty_history_off_hint)).assertIsDisplayed()
            val action = enable.getUnclippedBoundsInRoot()
            val body = ui.onRoot().getUnclippedBoundsInRoot()
            check(action.top > hint.getUnclippedBoundsInRoot().bottom)
            check(kotlin.math.abs((body.left + body.right - action.left - action.right).value) < 2f)
            if (InstrumentationRegistry.getArguments().getString("haruEmptyPreview") == "true" &&
                android.os.Build.VERSION.SDK_INT >= 26 && app.packageName.endsWith(".regression.nativedebug")) {
                // Only this synthetic, empty tab is ever exported. Never capture a user’s history.
                val image = ui.onRoot().captureToImage().asAndroidBitmap()
                File(app.cacheDir, "history-empty-preview.png").outputStream().use {
                    check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        } finally { app.deleteSharedPreferences("test-empty-history-tab") }
    }

    @Test fun historyPromptCentersAndReactsToPrivateModeWithoutChangingIt() {
        // An isolated file: never touch the actual recording choices on the test device.
        val state = app.getSharedPreferences("test-history-prompt", android.content.Context.MODE_PRIVATE)
        state.edit().clear().apply()
        try {
            ui.setContent {
                MaterialTheme { Box(Modifier.testTag("history-container")) { EmptyHistory(state) } }
            }
            val enable = ui.onNodeWithText(app.getString(R.string.empty_history_enable))
            val button = enable.assertIsDisplayed().getUnclippedBoundsInRoot()
            val bounds = ui.onNodeWithTag("history-container").getUnclippedBoundsInRoot()
            check(kotlin.math.abs((bounds.left + bounds.right - button.left - button.right).value) < 2f)
            check(button.right - button.left < bounds.right - bounds.left)
            ui.onNode(isToggleable()).assertDoesNotExist()
            enable.performClick()
            awaitText(app.getString(R.string.empty_history_on_hint))
            enable.assertDoesNotExist()
            check(state.getBoolean(SAVE_VISITS, false))
            state.edit().putBoolean(PRIVATE_MODE, true).apply()
            awaitText(app.getString(R.string.empty_history_private))
            check(state.getBoolean(SAVE_VISITS, false))
            state.edit().putBoolean(SAVE_VISITS, false).apply()
            ui.waitForIdle()
            enable.assertDoesNotExist()
            check(state.getBoolean(PRIVATE_MODE, false))
        } finally {
            app.deleteSharedPreferences("test-history-prompt")
        }
    }

    @Test fun promptButtonIsReachableOnShortWindowWithLargeFont() {
        val state = app.getSharedPreferences("test-compact-history", android.content.Context.MODE_PRIVATE)
        state.edit().clear().apply()
        try {
            ui.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.8f)) {
                    MaterialTheme { Box(Modifier.size(250.dp, 155.dp)) { EmptyHistory(state) } }
                }
            }
            ui.onNodeWithText(app.getString(R.string.empty_history_enable)).performScrollTo()
                .assertIsDisplayed().performClick()
            awaitText(app.getString(R.string.empty_history_on_hint))
        } finally {
            app.deleteSharedPreferences("test-compact-history")
        }
    }

    @Test fun emptyLaterHidesControlsUntilThereIsDataAndClearFiltersRestoresRows() {
        start(LocalShelf.LATER)
        awaitText(app.getString(R.string.empty_later_title))
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.shelves_manage)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.local_queue_play_all)).assertDoesNotExist()
        val video = Video(Site.R34, "14", "Target", "")
        runBlocking { store.setLocal(LocalShelf.LATER, video, true) }
        awaitText(video.title)
        ui.onNode(hasSetTextAction()).performTextInput("absent")
        ui.onNode(hasSetTextAction()).performImeAction()
        awaitText(app.getString(R.string.libscope_filtered_empty))
        ui.onNode(hasSetTextAction()).assertTextContains("absent")
        ui.onNodeWithText(app.getString(R.string.empty_clear_filters)).performClick()
        awaitText(video.title)
        ui.onNode(hasSetTextAction()).assert(!hasText("absent"))
    }

    @Test fun folderFirstPageFailureOffersRetryThenShowsRealEmptyState() {
        var calls = 0
        ui.setContent {
            MaterialTheme {
                LocalLibraryScreen({}, 14L, {}, store = store,
                    loadLibraries = { listOf(LocalLibrary(14L, "Test folder", 0)) },
                    loadVideos = {
                        if (calls++ == 0) error("temporary failure")
                        emptyList()
                    })
            }
        }
        awaitText(app.getString(R.string.empty_load_failed))
        ui.onNodeWithText(app.getString(R.string.storage_library_empty)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.storage_retry)).performClick()
        awaitText(app.getString(R.string.storage_library_empty))
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.local_queue_play_all)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.shelves_manage)).assertIsEnabled()
    }

    @Test fun historyAggregatesProgressAndVisitsAndConfirmsTheirRemoval() {
        val r34 = Video(Site.R34, "42", "Fixture A", "")
        val hanime = Video(Site.HANIME, "42", "Fixture B", "")
        val folder = runBlocking {
            val id = store.createLibrary("Test folder")
            store.addToFolders(setOf(id), listOf(r34))
            store.setLocal(LocalShelf.LATER, hanime, true)
            store.record(r34, 30_000L, 90_000L)
            store.recordVisit(hanime) { true }
            id
        }
        start(LocalShelf.BROWSE)
        awaitText(hanime.title)
        ui.onNodeWithText(app.getString(R.string.local_shelf_today)).assertExists()
        filter(R.string.storage_history)
        awaitText(r34.title)
        ui.onNodeWithText(app.getString(R.string.local_shelf_progress, 33)).assertExists()
        ui.onNodeWithText(hanime.title).assertDoesNotExist()
        filter(R.string.local_shelf_browsed)
        awaitText(hanime.title)
        ui.onNodeWithText(r34.title).assertDoesNotExist()
        filter(R.string.local_shelf_any)
        ui.onNodeWithText(app.getString(R.string.local_shelf_all)).performClick()
        ui.onNode(hasText(Site.R34.label) and hasAnyAncestor(isPopup())).performClick()
        awaitText(r34.title)
        ui.onNodeWithText(hanime.title).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.shelves_manage)).performClick()
        ui.onNodeWithText(app.getString(R.string.local_shelf_clear)).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.local_shelf_select)).performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.storage_cancel)).performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.storage_remove)).performClick()
        ui.onNodeWithText(app.getString(R.string.local_shelf_history_remove_hint)).assertExists()
        ui.onNodeWithText(app.getString(R.string.storage_cancel)).performClick()
        check(runBlocking { store.position(r34) == 30_000L })
        ui.onNodeWithContentDescription(app.getString(R.string.storage_remove)).performClick()
        ui.onNodeWithText(app.getString(R.string.storage_remove)).performClick()
        awaitText(app.getString(R.string.libscope_filtered_empty))
        ui.onNodeWithText(Site.R34.label).performClick()
        ui.onNode(hasText(app.getString(R.string.local_shelf_all)) and hasAnyAncestor(isPopup())).performClick()
        awaitText(hanime.title)
        manage(R.string.local_shelf_clear)
        ui.onNodeWithText(app.getString(R.string.local_shelf_clear)).performClick()
        awaitText(app.getString(R.string.local_shelf_empty_browse))
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.shelves_manage)).assertDoesNotExist()
        runBlocking {
            check(store.localVideos(LocalShelf.BROWSE).isEmpty())
            check(folder in store.libraryIds(r34))
            check(store.containsLocal(LocalShelf.LATER, hanime))
            check(store.position(r34) == 0L)
        }
    }

    @Test fun finishedFilterAndClearNeverChangeProgressOrOpenAnImplicitQueue() {
        val watching = Video(Site.R34, "120", "Watching", "")
        val done = Video(Site.HANIME, "120", "Watched item", "")
        runBlocking {
            store.setLocal(LocalShelf.LATER, done, true)
            store.setLocal(LocalShelf.LATER, watching, true)
            store.markCompleted(listOf(done), true)
            store.record(watching, 12_000, 60_000)
        }
        var opened: String? = null
        start(LocalShelf.LATER) { opened = it.storageId }
        awaitText(watching.title)
        ui.onNodeWithText(app.getString(R.string.local_queue_play_all)).assertIsEnabled()
        ui.onNodeWithText(watching.title).performClick()
        ui.runOnIdle { check(opened == watching.storageId) }
        filter(R.string.local_shelf_unfinished)
        awaitText(watching.title)
        ui.onNodeWithText(done.title).assertDoesNotExist()
        ui.onNodeWithText(app.getString(R.string.local_shelf_clear_finished)).assertDoesNotExist()
        filter(R.string.local_shelf_completed)
        awaitText(done.title)
        ui.onNodeWithText(watching.title).assertDoesNotExist()
        manage(R.string.local_shelf_clear_finished)
        ui.onNodeWithText(app.getString(R.string.storage_cancel)).performClick()
        check(runBlocking { store.containsLocal(LocalShelf.LATER, done) })
        manage(R.string.local_shelf_clear_finished)
        ui.onNodeWithText(app.getString(R.string.local_shelf_clear)).performClick()
        awaitText(app.getString(R.string.libscope_filtered_empty))
        runBlocking {
            check(store.localVideos(LocalShelf.LATER).single().video.storageId == watching.storageId)
            check(store.localVideos(LocalShelf.BROWSE, filter = WatchFilter.COMPLETED).single().video.storageId == done.storageId)
            check(store.position(watching) == 12_000L)
        }
    }

    @Test fun batchDefaultFolderAndUnmarkKeepBothSitesOnTheList() {
        val a = Video(Site.R34, "73", "Batch A", "")
        val b = Video(Site.HANIME, "73", "Batch B", "")
        val folder = runBlocking {
            store.setLocal(LocalShelf.LATER, a, true)
            store.setLocal(LocalShelf.LATER, b, true)
            store.markCompleted(listOf(a, b), true)
            store.libraries().single { it.isDefault }
        }
        fun selectBoth() {
            awaitText(a.title)
            manage(R.string.local_shelf_select)
            ui.onNodeWithText(a.title).performClick()
            ui.onNodeWithText(b.title).performClick()
            ui.onNodeWithText(app.getString(R.string.local_shelf_selected, 2)).assertExists()
        }
        start(LocalShelf.LATER)
        selectBoth()
        ui.onNodeWithContentDescription(app.getString(R.string.device_add_folders)).performClick()
        awaitText(folder.name)
        ui.onNodeWithText(app.getString(R.string.account_done)).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 &&
            ui.onAllNodesWithText(folder.name).fetchSemanticsNodes().isEmpty() }
        filter(R.string.local_shelf_completed)
        selectBoth()
        ui.onNodeWithContentDescription(app.getString(R.string.local_shelf_mark_options)).performClick()
        ui.onNodeWithText(app.getString(R.string.local_shelf_unmark)).performClick()
        awaitText(app.getString(R.string.libscope_filtered_empty))
        runBlocking {
            check(store.localVideos(LocalShelf.LATER).size == 2)
            check(store.localVideos(LocalShelf.LATER).none { it.completed })
            check(listOf(a, b).all { folder.id in store.libraryIds(it) })
        }
    }

    @Test fun pagingAndMultiSelectionUseSiteQualifiedKeysAndRespectSearch() {
        val videos = (1..50).map { Video(Site.R34, "$it", "Entry $it", "") }
        val other = Video(Site.HANIME, "1", "Second source", "")
        runBlocking {
            store.setLocal(LocalShelf.LATER, other, true)
            for (video in videos.asReversed()) store.setLocal(LocalShelf.LATER, video, true)
        }
        start(LocalShelf.LATER)
        awaitText("Entry 1")
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(47)
        awaitText("Entry 49")
        list.performScrollToIndex(50)
        awaitText(other.title)
        ui.onNode(hasSetTextAction()).performTextInput("Entry")
        ui.onNode(hasSetTextAction()).performImeAction()
        awaitText("Entry 1")
        manage(R.string.local_shelf_select)
        ui.onNodeWithText("Entry 1").performClick()
        list.performScrollToIndex(47)
        awaitText("Entry 49")
        ui.onNodeWithText("Entry 49").performClick()
        ui.onNodeWithText(app.getString(R.string.local_shelf_selected, 2)).assertExists()
        ui.onNodeWithContentDescription(app.getString(R.string.storage_remove)).performClick()
        ui.onNode(hasText(app.getString(R.string.storage_remove)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).assertTextContains("Entry")
        runBlocking {
            check(!store.containsLocal(LocalShelf.LATER, videos.first()))
            check(!store.containsLocal(LocalShelf.LATER, videos[48]))
            check(store.containsLocal(LocalShelf.LATER, other))
            check(store.localVideos(LocalShelf.LATER).size == 49)
        }
    }
}
