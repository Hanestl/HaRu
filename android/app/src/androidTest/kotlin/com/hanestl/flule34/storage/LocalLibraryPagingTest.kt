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
        ui.waitUntil(10_000) { !picking.value && !present("Sample 1") && present("Sample 2") }

        // The old look-ahead is now the last row of page one. Page two must still load.
        val grid = ui.onNode(hasScrollToIndexAction())
        grid.performScrollToIndex(47)
        ui.waitUntil(10_000) { present("Sample 49") }
        grid.performScrollToIndex(48)
        ui.waitUntil(10_000) { present("Sample 50") }
    }
}
