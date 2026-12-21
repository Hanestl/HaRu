package com.hanestl.flule34

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hanestl.flule34.account.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AutomaticPagingTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun hiddenFootersWaitForVisibilityAndOnlyFireOncePerCursor() {
        val active = mutableStateOf(false)
        val page = mutableIntStateOf(2)
        val requests = mutableListOf<Int>()
        ui.setContent {
            LazyColumn(Modifier.height(160.dp)) {
                items(16) { Text("Offline $it", Modifier.height(48.dp)) }
                item { PageBoundary(page.intValue, active.value) { requests.add(page.intValue) } }
            }
        }
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(16)
        ui.mainClock.advanceTimeBy(450)
        ui.runOnIdle { check(requests.isEmpty()) }
        list.performScrollToIndex(0)
        ui.runOnIdle { active.value = true }
        ui.mainClock.advanceTimeBy(450)
        ui.runOnIdle { check(requests.isEmpty()) }
        list.performScrollToIndex(16)
        ui.waitUntil(5_000) { requests.size == 1 }
        ui.runOnIdle { page.intValue++ }
        ui.waitUntil(5_000) { requests.size == 2 }
        ui.mainClock.advanceTimeBy(450)
        ui.runOnIdle { check(requests == listOf(2, 3)) }
    }

    @Test fun playlistDialogAutoFillsThenWaitsForRetryWithoutLosingFirstPage() {
        val requests = mutableListOf<Int>()
        ui.setContent {
            MaterialTheme {
                val tasks = rememberTasks()
                val pages = rememberShelfPages(tasks) { page ->
                    requests.add(page)
                    when {
                        page == 2 && requests.size == 2 -> throw java.io.IOException("Offline")
                        page > 2 -> Page()
                        else -> Page(items = listOf(CollectionItem("$page", "List $page", "/lists/$page/")))
                    }
                }
                PlaylistMembershipDialog(Site.HANIME, tasks, pages, emptySet(), { _, _ -> }, {}, {}, {})
            }
        }
        val retry = ui.activity.getString(R.string.account_retry)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("List 1").assertIsDisplayed()
        ui.mainClock.advanceTimeBy(1_000)
        ui.runOnIdle { check(requests == listOf(1, 2)) }
        ui.onNodeWithText(retry).performClick()
        ui.waitUntil(5_000) { requests.size == 4 }
        ui.onNodeWithText("List 2").assertIsDisplayed()
        ui.runOnIdle { check(requests == listOf(1, 2, 2, 3)) }
    }
}
