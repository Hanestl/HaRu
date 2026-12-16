package com.hanestl.flule34.account

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PlaylistPickerRefreshTest {
    private fun row(id: String, count: Int? = null) = CollectionItem(id, id, "/$id/", videoCount = count)

    @Test fun partialDirectoryAndUnknownCountsDoNotDisproveWarmSelection() = runTest {
        val pages = ShelfPages { n -> if (n == 1) Page(items = listOf(row("A"))) else Page() }
        val edits = PlaylistMembershipEdits(setOf("A", "B"))
        pages.load(1)
        assertFalse(edits.needsRecheck(pages))
        pages.load(2)
        assertTrue(edits.needsRecheck(pages))
        edits.detailUpdated(setOf("A"))
        assertFalse(edits.needsRecheck(pages))
    }

    @Test fun emptySelectedListRechecksOnceEvenWhenRemoteStillDisagrees() = runTest {
        val pages = ShelfPages { Page(items = listOf(row("A", 0), row("B", 1))) }
        pages.load(1)
        val edits = PlaylistMembershipEdits(setOf("A"))
        assertTrue(edits.needsRecheck(pages))
        edits.refresh({ setOf("A", "B") })
        edits.detailUpdated(emptySet())
        assertEquals(setOf("A", "B"), edits.selected)
        assertFalse(edits.needsRecheck(pages))
    }

    @Test fun confirmedEditsSurviveStaleCountsAndRefresh() = runTest {
        val pages = ShelfPages { Page(items = listOf(row("A", 0), row("B"))) }
        pages.load(1)
        val edits = PlaylistMembershipEdits(setOf("B"))
        edits.change("A", true) {}
        edits.change("B", false) {}
        edits.detailUpdated(setOf("A", "B"))
        assertFalse(edits.needsRecheck(pages))
        edits.refresh({ setOf("B", "C") })
        assertEquals(setOf("A", "C"), edits.selected)
        val removed = mutableListOf<String>()
        edits.finish { removed += it }
        assertEquals(listOf("B"), removed)
    }

    @Test fun retryKeepsTheOldPairUntilBothReadsSucceed() = runTest {
        val tasks = Tasks(this)
        var reads = 0
        val pages = ShelfPages {
            when (++reads) {
                1 -> Page(items = listOf(row("old")))
                2 -> throw IOException()
                else -> Page(items = listOf(row("new")))
            }
        }
        pages.load(1)
        val edits = PlaylistMembershipEdits(setOf("old"))
        var offline = true
        tasks.launchRead {
            edits.refresh({ if (offline) throw IOException() else setOf("new") }) { pages.load(1) }
        }
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.canRetryRead)
        assertEquals(1, reads)
        offline = false
        tasks.retryOr { fail() }
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.canRetryRead)
        assertEquals(listOf(row("old")), pages.content.items)
        assertEquals(setOf("old"), edits.selected)
        tasks.retryOr { fail() }
        testScheduler.advanceUntilIdle()
        assertEquals(0, tasks.error)
        assertEquals(listOf(row("new")), pages.content.items)
        assertEquals(setOf("new"), edits.selected)
    }
}
