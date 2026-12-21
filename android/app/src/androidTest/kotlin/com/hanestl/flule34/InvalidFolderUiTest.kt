package com.hanestl.flule34

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InvalidFolderUiTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val missing = Video(Site.R34, "81", "Missing", "")
    private val other = Video(Site.HANIME, "81", "Not missing", "")

    @Test fun unavailableCardNeverStartsWebsiteReadsAndKeepsLocalRemoval() {
        var closed = false
        var removed = false
        ui.setContent {
            MaterialTheme {
                com.hanestl.flule34.feed.VideoActions(missing, {}, signedIn = true, unavailable = true,
                    loadDetail = { _, _ -> error("Unexpected detail request") },
                    fetch = { error("Unexpected account request") },
                    removeFromLibrary = { removed = true }) { closed = true }
            }
        }
        ui.onNodeWithText(app.getString(R.string.invalid_recheck)).assertExists()
        ui.onNodeWithText(app.getString(R.string.invalid_copy_link)).assertExists()
        ui.onNodeWithText(app.getString(R.string.invalid_folders)).assertExists()
        ui.onNodeWithText(app.getString(R.string.storage_remove_from)).performScrollTo().performClick()
        ui.runOnIdle { assertTrue(closed && removed) }
    }

    @Test fun cleanupRequiresExplicitConfirmationAndRechecksMembership() {
        val invalid = MutableStateFlow(setOf("81", "99"))
        var loads = 0
        var closed = false
        ui.setContent {
            MaterialTheme {
                InvalidFolderDialog(
                    loadAll = { if (++loads == 1) listOf(missing, other) else listOf(other) },
                    check = { error("No automatic request") },
                    remove = { error("No longer a member") }, invalid = invalid,
                ) { closed = true }
            }
        }
        val clean = app.getString(R.string.invalid_clean, 1)
        ui.onNodeWithText(clean).performClick()
        ui.runOnIdle { assertTrue(closed); assertEquals(2, loads) }
    }

    @Test fun inspectionDoesNotRemoveAnythingUntilConfirmed() {
        // The other site had an old badge, but its recheck now times out.
        val invalid = MutableStateFlow(setOf("hanime1:81"))
        val removed = mutableListOf<Video>()
        ui.setContent {
            MaterialTheme {
                InvalidFolderDialog(loadAll = { listOf(missing, other) }, check = { video ->
                    if (video == missing) invalid.value = invalid.value + "81"
                    video == missing
                }, remove = { removed += it }, invalid = invalid) {}
            }
        }
        val clean = app.getString(R.string.invalid_clean, 1)
        ui.onNodeWithText(clean).assertExists()
        ui.onNodeWithText(app.getString(R.string.invalid_scan)).performScrollTo().performClick()
        val finished = app.getString(R.string.invalid_checked, 2, 2, 1)
        ui.waitUntil(5000) { ui.onAllNodesWithText(finished).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertTrue(removed.isEmpty()) }
        ui.onNodeWithText(clean).performClick()
        ui.runOnIdle { assertEquals(listOf(missing), removed) }
    }
}
