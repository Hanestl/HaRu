package com.hanestl.flule34.account

import android.view.KeyEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

class PlaylistMembershipDialogTest {
    @get:Rule val ui = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val item = CollectionItem("7", "Offline playlist", "/list/7")
    private val done get() = ui.onNodeWithText(instrumentation.targetContext.getString(R.string.account_done))

    @Test fun hanimeWaitsForWriteBeforeAllowingDoneOrPreview() = delayedWrite(Site.HANIME, fail = false)
    @Test fun ruleUnlocksAfterFailedRemovalWithoutChangingSelection() = delayedWrite(Site.R34, fail = true)

    @Test fun rulePickerTracksWarmRefresh() = warmRefresh(Site.R34)
    @Test fun hanimePickerTracksWarmRefresh() = warmRefresh(Site.HANIME)

    private fun warmRefresh(site: Site) {
        val video = Video(site, "42", "Fixture", "/video/42/")
        var remote by mutableStateOf(emptySet<String>())
        val gate = CompletableDeferred<Unit>()
        val removed = mutableListOf<String>()
        ui.setContent {
            MaterialTheme {
                val tasks = rememberTasks()
                val pages = rememberShelfPages(tasks) { Page(items = listOf(item)) }
                val edits = rememberPlaylistEdits(video, remote)
                PlaylistMembershipDialog(site, tasks, pages, edits.selected, write = { id, include ->
                    edits.change(id, include) { gate.await() }
                }, browse = {}, create = {}, close = { edits.finish { removed += it } })
            }
        }
        val checkbox = ui.onNode(isToggleable())
        checkbox.assertIsOff()
        ui.runOnIdle { remote = setOf(item.id) }
        checkbox.assertIsOn().performClick()
        ui.runOnIdle { remote = setOf(item.id, "8") }
        checkbox.assertIsNotEnabled()
        ui.runOnIdle { gate.complete(Unit) }
        checkbox.assertIsEnabled().assertIsOff()
        ui.runOnIdle { remote = setOf(item.id, "9") }
        checkbox.assertIsOff()
        done.performClick()
        ui.runOnIdle { check(removed == listOf(item.id)) }
    }

    private fun delayedWrite(site: Site, fail: Boolean) {
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        var previews = 0
        var open by mutableStateOf(true)
        ui.setContent {
            if (open) MaterialTheme {
                val tasks = rememberTasks()
                val pages = rememberShelfPages(tasks) { Page(items = listOf(item)) }
                var selected by remember { mutableStateOf(if (fail) setOf(item.id) else emptySet()) }
                PlaylistMembershipDialog(site, tasks, pages, selected, write = { id, include ->
                    check(id == item.id && include != fail)
                    writes++
                    gate.await()
                    if (fail) rejected()
                    selected = setOf(id)
                }, browse = { previews++ }, create = {}, close = { open = false })
            }
        }
        val checkbox = ui.onNode(isToggleable())
        val name = ui.onNodeWithText(item.name)
        checkbox.performClick()
        ui.runOnIdle { check(writes == 1) }
        done.assertIsNotEnabled().performTouchInput { click() }
        name.assertIsNotEnabled().performTouchInput { click() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        checkbox.assertIsNotEnabled()
        ui.runOnIdle {
            check(open && previews == 0)
            gate.complete(Unit)
        }
        if (fail) ui.onNodeWithText(instrumentation.targetContext.getString(R.string.account_failure)).assertExists()
        checkbox.assertIsEnabled().assertIsOn()
        name.assertIsEnabled().performClick()
        done.assertIsEnabled().performClick()
        ui.runOnIdle { check(!open && previews == 1 && writes == 1) }
    }

    @Test fun renamingPrivatePlaylistKeepsVisibilityAndExactMultilineDescription() {
        val original = PlaylistForm("Original", "  First line\n\n  Second line  ", privateList = true)
        var saved: PlaylistForm? = null
        ui.setContent {
            MaterialTheme {
                PlaylistFormDialog(Site.R34, creating = false, original, dismiss = {}) { saved = it }
            }
        }
        ui.onNodeWithText(original.title).performTextReplacement("Renamed")
        ui.onNodeWithText(instrumentation.targetContext.getString(R.string.account_save)).performClick()
        ui.runOnIdle { check(saved == original.copy(title = "Renamed")) }
    }

    @Test fun backCanDismissWhileTheFirstPageIsStillLoading() {
        val gate = CompletableDeferred<Unit>()
        var started = false
        var open by mutableStateOf(true)
        ui.setContent {
            if (open) MaterialTheme {
                val tasks = rememberTasks()
                val pages = rememberShelfPages(tasks) {
                    started = true
                    gate.await()
                    Page()
                }
                PlaylistMembershipDialog(Site.R34, tasks, pages, emptySet(), write = { _, _ -> },
                    browse = {}, create = {}, close = { open = false })
            }
        }
        done.assertIsEnabled()
        ui.runOnIdle { check(started) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.runOnIdle { check(!open) }
    }
}
