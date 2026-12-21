package com.hanestl.flule34.account

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QueuePanelTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val videos = List(80) { Video(Site.R34, "$it", "Episode $it", "") }
    private val index = mutableIntStateOf(40)
    private val full = mutableStateOf(false)
    private var players = 0

    private fun show(compact: Boolean = false) {
        ui.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, if (compact) 1.55f else 1f)) {
                    Box(if (compact) Modifier.size(300.dp, 408.dp) else Modifier.fillMaxSize()) {
                        QueueWorkspace(full.value, player = {
                            DisposableEffect(Unit) { players++; onDispose {} }
                            Box(Modifier.fillMaxSize().testTag("surface"))
                        }) {
                            var mode by remember { mutableStateOf(QueueMode.ALL) }
                            QueuePanel(videos, index.intValue, setOf("41"), mode, loading = false,
                                hasPrevious = true, onMode = { mode = it },
                                onPrevious = { index.intValue-- }, onNext = { index.intValue++ },
                                onSelect = { index.intValue = it }, retry = null) { Text("Info") }
                        }
                    }
                }
            }
        }
    }

    @Test fun listTracksEntryOnlyAndScrollingDoesNotInterruptPlayback() {
        show()
        ui.onNodeWithTag("queue-pager").performTouchInput { swipeLeft() }
        ui.onNodeWithTag("queue-list-tab").assertIsSelected()
        ui.onNodeWithTag("queue-entry-40").assertIsDisplayed().assertIsSelected()
        ui.onNodeWithTag("queue-entry-41").assertIsNotEnabled()
        ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("queue-items"))).performScrollToIndex(7)
        ui.onNodeWithTag("queue-entry-7").assertIsDisplayed()
        val position = ui.onNodeWithTag("queue-entry-7").getUnclippedBoundsInRoot().top
        for (mode in listOf("RANDOM", "ALL", "STOP", "ONE")) {
            ui.onNodeWithTag("queue-mode").performClick()
            ui.onNodeWithTag("queue-mode-$mode").performClick()
            assertEquals(position, ui.onNodeWithTag("queue-entry-7").getUnclippedBoundsInRoot().top)
        }
        ui.runOnIdle { index.intValue = 43 }
        ui.onNodeWithTag("queue-entry-7").assertIsDisplayed().performClick()
        ui.onNodeWithTag("queue-entry-7").assertIsSelected()
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_next)).performClick()
        ui.onNodeWithTag("queue-info-tab").performClick()
        ui.onNodeWithText("Info").assertIsDisplayed()
        ui.runOnIdle { assertEquals(8, index.intValue); assertEquals(1, players) }
    }

    @Test fun compactControlsStayReachableAndFullscreenKeepsThePlayerAndTab() {
        show(compact = true)
        ui.onNodeWithTag("queue-mode").assertIsDisplayed().performClick()
        ui.onNodeWithTag("queue-mode-RANDOM").performClick()
        ui.onNodeWithTag("queue-list-tab").assertIsDisplayed().performClick()
        ui.onNodeWithTag("queue-entry-40").assertIsDisplayed()
        ui.runOnIdle { full.value = true }
        ui.onNodeWithTag("queue-list-tab").assertDoesNotExist()
        ui.onNodeWithTag("surface").assertIsDisplayed()
        ui.runOnIdle { full.value = false }
        ui.onNodeWithTag("queue-list-tab").assertIsSelected()
        ui.onNodeWithContentDescription(ui.activity.getString(R.string.queue_previous)).assertIsDisplayed()
        ui.runOnIdle { assertEquals(1, players) }
    }
}
