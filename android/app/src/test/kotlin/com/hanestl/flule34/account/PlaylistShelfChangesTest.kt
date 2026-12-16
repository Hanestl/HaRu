package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PlaylistShelfChangesTest {
    private fun video(id: String) = Video(Site.R34, id, id, "")

    @Test fun finalRemovalRefillsTheShiftedRowBeforeTheNextQueuePage() = runTest {
        val calls = mutableListOf<Int>()
        val removed = video("1")
        var rows = listOf(removed, video("2"), video("3"), video("4"))
        val pages = ShelfPages { n ->
            calls += n
            Page(videos = rows.drop((n - 1) * 2).take(2))
        }
        pages.load(1)
        val picker = PlaylistMembershipEdits(setOf("A", "B"))
        picker.change("A", false) { rows = rows - removed }
        picker.change("B", false) {}
        picker.change("B", true) {}
        assertEquals(listOf(removed, video("2")), pages.content.videos)
        picker.finish { id ->
            assertEquals("A", id)
            pages.videoRemoved(removed)
        }
        assertEquals(listOf(video("2")), pages.content.videos)
        assertTrue(pages.needsRefill)
        pages.refillVideos()
        pages.load(pages.number + 1)
        assertEquals(listOf(1, 1, 2), calls)
        assertEquals(rows, pages.content.videos)
    }

    @Test fun failedWriteRecheckAndUntouchedListsDoNotRemoveTheCard() = runTest {
        val picker = PlaylistMembershipEdits(setOf("A", "B", "C"))
        picker.change("A", false) {}
        picker.change("A", true) {}
        val failed = runCatching { picker.change("B", false) { throw IOException() } }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(setOf("A", "B", "C"), picker.selected)
        picker.finish { fail("Unexpected removal: $it") }
    }

    @Test fun failedRecheckKeepsLastSuccessfulRemoval() = runTest {
        val picker = PlaylistMembershipEdits(setOf("A"))
        picker.change("A", false) {}
        assertTrue(runCatching { picker.change("A", true) { throw IOException() } }.isFailure)
        val removed = mutableListOf<String>()
        picker.finish { removed += it }
        assertEquals(listOf("A"), removed)
    }

    @Test fun cancellingEditPreservesFailedDirectoryCompletionOnBothSites() = runTest {
        for (site in Site.entries) {
            val key = ShelfKey(site, "fixture", Shelf.PLAYLISTS)
            val cache = ShelfCache()
            val head = CollectionItem("A", "A", "/A/")
            val tail = CollectionItem("B", "B", "/B/")
            cache.preload(key) { Page(items = listOf(head)) }
            var offline = true
            val pages = ShelfPages(site, key, cache) { n ->
                if (offline) {
                    assertEquals(2, n)
                    throw IOException()
                }
                when (n) {
                    1 -> Page(items = listOf(head))
                    2 -> Page(items = listOf(tail))
                    else -> Page()
                }
            }
            val tasks = Tasks(this)
            tasks.launchRead { pages.revalidate() }
            testScheduler.advanceUntilIdle()
            assertTrue(tasks.error != 0 && tasks.canRetryRead)
            var editor: CollectionItem? = null
            tasks.loadPlaylistForm(Tasks(this)) { editor = head }
            testScheduler.advanceUntilIdle()
            assertEquals(head, editor)
            editor = null // Cancel without saving.
            assertEquals(listOf(head), pages.content.items)
            assertTrue(tasks.error != 0 && tasks.canRetryRead)
            offline = false
            tasks.retryOr { error("Missing directory completion retry") }
            testScheduler.advanceUntilIdle()
            assertEquals(listOf(head, tail), pages.content.items)
            assertTrue(pages.end && tasks.error == 0)
        }
    }
}
