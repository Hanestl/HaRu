package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.FeedPage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TimelinePagingTest {
    @Test fun prefetchOffReadsOnePagePerDemandAndNeverSpinsOnDuplicate() = runTest {
        val timeline = Timeline()
        val requested = mutableListOf<Int>()
        val clip = Video(Site.R34, "1", "Fixture", "")
        val fetch: suspend (Int) -> FeedPage = { requested.add(it); FeedPage(listOf(clip)) }
        timeline.loadPage(1, false, fetch)
        assertEquals(listOf(1), requested)
        assertTrue(timeline.more)
        timeline.loadPage(timeline.next, false, fetch)
        assertFalse(timeline.more)
        assertEquals(listOf(1, 2), requested)
        assertEquals(listOf(clip), timeline.videos)
    }

    @Test fun prefetchOnStillFillsShortResultsInBoundedBatches() = runTest {
        val timeline = Timeline()
        val requested = mutableListOf<Int>()
        timeline.loadPage(1, true) { page ->
            requested.add(page)
            FeedPage(listOf(Video(Site.HANIME, "$page", "Fixture", "")))
        }
        assertEquals(listOf(1, 2, 3), requested)
        assertTrue(timeline.more)
        assertEquals(4, timeline.next)
    }
}
