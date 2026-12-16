package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ShelfRetryTest {
    private val calls = mutableListOf<Int>()
    private fun shelf(last: Int = 4) = ShelfPages { n ->
        calls += n
        if (calls.size == 2) throw IOException("List offline")
        if (n > last) Page() else Page(videos = listOf(Video(Site.R34, "$n", "Row $n", "")))
    }

    @Test fun listRetryContinuesAfterQueueRecoveredFailedPage() = runTest {
        val tasks = Tasks(this)
        val pages = shelf()
        pages.load(1)
        pages.requestNext(tasks)
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.error != 0 && tasks.canRetryRead)
        assertEquals(1, pages.number)

        pages.load(pages.number + 1) // Queue reads outside the list task.
        tasks.retryOr { error("Unexpected refresh") }
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(1, 2, 2, 3), calls)
        assertEquals(listOf("1", "2", "3"), pages.content.videos.map { it.id })
        assertEquals(0, tasks.error)
        assertFalse(tasks.canRetryRead)
    }

    @Test fun queueAtEndClearsRetryWithoutFetchingOrCountingAnotherPage() = runTest {
        val tasks = Tasks(this)
        val pages = shelf(last = 1)
        var extraPages = 0
        pages.load(1)
        pages.requestNext(tasks) { extraPages++ }
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.canRetryRead)
        pages.load(pages.number + 1)
        assertTrue(pages.end)

        tasks.retryOr { error("Unexpected refresh") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 2), calls)
        assertEquals(0, extraPages)
        assertEquals(0, tasks.error)
        assertFalse(tasks.canRetryRead)
    }

    @Test fun searchRetryCountsQueueProgressTowardThreePageLimit() = runTest {
        val tasks = Tasks(this)
        val pages = shelf()
        pages.load(1)
        pages.searchMore(tasks, PlaylistFilter("Missing"))
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.canRetryRead)
        repeat(2) { pages.load(pages.number + 1) }

        tasks.retryOr { error("Unexpected refresh") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 2, 3, 4), calls)
        assertEquals(4, pages.number)
        assertEquals(0, tasks.error)
    }
}
