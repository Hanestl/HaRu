package com.hanestl.flule34.storage

import android.database.sqlite.SQLiteDatabase
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.PlaylistFilter
import com.hanestl.flule34.account.PlaylistOrder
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
class LocalLibraryPagingTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
    private val ui = createAndroidComposeRule<ComponentActivity>()
    private lateinit var store: LocalStore

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        private lateinit var file: File
        private lateinit var original: Options

        override fun before() {
            file = File.createTempFile("library-pages-", ".sqlite", app.cacheDir)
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

    @Test fun allResultsAndGridPagesUseIdenticalSiteFilterAndOrder() = runBlocking {
        val id = store.createLibrary("Queue fixture")
        val entries = (1..75).flatMap { i ->
            Site.entries.map { site -> Video(site, i.toString(), "Clip ${1000 - i}", "", rating = 80 + i % 15) }
        }
        store.addToFolders(setOf(id), entries)
        val filter = PlaylistFilter(query = "CLIP", order = PlaylistOrder.TITLE, minRating = 83)
        val oneSite = LocalVideoSource(store, id, site = Site.HANIME)
        val sorted = filter.select(entries.filter { it.site == Site.HANIME })
        check(sorted.size > 48)
        val visible = oneSite.page(filter, 48, 0) + oneSite.page(filter, 48, 48)
        check(visible.map { it.storageId } == sorted.map { it.storageId })
        check(oneSite.all(filter) == visible)
        check(oneSite.all(PlaylistFilter()).size == 75)
        check(LocalVideoSource(store, id).all(PlaylistFilter()).size == 150)
    }

    @Test fun defaultFolderIsPinnedAndClearRequiresConfirmation() {
        val entry = Video(Site.R34, "test-video", "Example", "")
        val folder = runBlocking {
            val row = store.libraries().single { it.isDefault }
            store.addToLibrary(row.id, entry)
            store.createLibrary("A different folder")
            row
        }
        ui.setContent {
            MaterialTheme {
                LocalLibraryScreen({}, null, {}, store = store, loadLibraries = {
                    libraries().filter { it.isDefault || it.name == "A different folder" }.sortedBy { it.isDefault }
                })
            }
        }
        val menu = hasContentDescription(app.getString(R.string.libscope_more_actions))
        ui.waitUntil(10_000) { ui.onAllNodes(menu).fetchSemanticsNodes().isNotEmpty() }
        fun clear() {
            ui.onAllNodes(menu)[0].performClick()
            ui.onNodeWithText(app.getString(R.string.storage_rename)).assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.storage_delete)).assertDoesNotExist()
            ui.onNodeWithText(app.getString(R.string.folder_clear)).performClick()
            ui.onNodeWithText(app.getString(R.string.folder_clear_confirm, folder.name)).assertIsDisplayed()
        }
        clear()
        ui.onNodeWithText(app.getString(R.string.storage_cancel)).performClick()
        runBlocking { check(store.libraryIds(entry).contains(folder.id)) }
        clear()
        ui.onNodeWithText(app.getString(R.string.folder_clear)).performClick()
        ui.waitUntil(10_000) { runBlocking { store.videos(folder.id).isEmpty() } }
        runBlocking { check(store.libraries().single { it.isDefault }.id == folder.id) }
    }

    @Test fun bulkMoveIncludesUnloadedResultsAndLeavesUnrelatedVideos() {
        val clips = (1..55).map { Video(Site.HANIME, "demo-$it", "Batch $it", "") }
        val other = Video(Site.R34, "demo-1", "Different", "")
        val (from, to) = runBlocking {
            val source = store.createLibrary("Move fixture")
            val target = store.createLibrary("Move target")
            store.addToFolders(setOf(source), clips + other)
            source to target
        }
        ui.setContent {
            MaterialTheme {
                LocalLibraryScreen({ error("Unexpected playback") }, from, {}, store = store,
                    loadLibraries = { libraries().filter { it.id == from || it.id == to } })
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("Batch")
        ui.onNodeWithText(app.getString(R.string.shelves_manage)).performClick()
        ui.onNodeWithText(app.getString(R.string.invalid_manage)).assertExists()
        val manage = hasText(app.getString(R.string.folder_manage)) and isEnabled()
        ui.waitUntil(10_000) { ui.onAllNodes(manage).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(manage).performClick()
        ui.onNodeWithText(app.getString(R.string.folder_all_results)).performClick()
        val count = hasText(app.getString(R.string.feed_selected_count, clips.size))
        ui.waitUntil(10_000) { ui.onAllNodes(count).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(app.getString(R.string.folder_move)).assertIsDisplayed().performClick()
        ui.onNodeWithText("Move target").performClick()
        ui.waitUntil(10_000) { runBlocking { store.videos(to).size == clips.size } }
        runBlocking { check(store.videos(from).single().storageId == other.storageId) }
    }

    @Test fun deselectingOpenLibraryRefreshesCardsAndDoesNotSkipLookAhead() {
        val videos = (1..50).map { Video(Site.R34, "sample-$it", "Sample $it", "") }
        val id = runBlocking {
            store.seedIfNeeded()
            val library = store.createLibrary("Paging fixture")
            for (video in videos.asReversed()) store.addToLibrary(library, video)
            library
        }
        val picking = mutableStateOf(false)
        ui.setContent {
            MaterialTheme {
                LocalLibraryScreen({ error("Unexpected playback") }, id, {}, store = store)
                if (picking.value) LibraryPicker(videos.first(), store) { picking.value = false }
            }
        }
        fun present(title: String) = ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
        ui.waitUntil(10_000) { present("Sample 1") }
        ui.runOnIdle { picking.value = true }
        val membership = hasText("Paging fixture") and isSelected()
        ui.waitUntil(10_000) { ui.onAllNodes(membership).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(membership).performClick()
        // Toggling a draft is not a write. Commit the picker before expecting the grid to change.
        ui.runOnIdle { check(picking.value) }
        ui.onNodeWithText(app.getString(R.string.account_done)).performClick()
        ui.waitUntil(10_000) { !picking.value && !present("Sample 1") && present("Sample 2") }

        // The old look-ahead is now the last row of page one. Page two must still load.
        val grid = ui.onNode(hasScrollToIndexAction())
        grid.performScrollToIndex(47)
        ui.waitUntil(10_000) { present("Sample 49") }
        grid.performScrollToIndex(48)
        ui.waitUntil(10_000) { present("Sample 50") }
    }
}
