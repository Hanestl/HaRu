package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.DiscoveryItem
import org.junit.Assert.*
import org.junit.Test

class SearchCollectionReturnTest {
    @Test fun returningFromLocalTitlePreservesCommittedResultsAndDoesNotSubmitDraft() {
        val state = FeedState().apply { search = true; commitSearch("Alpha"); scope = "video" }
        val timeline = state.searchTimeline.apply { next = 4 }
        state.input = "Beta"
        state.restoreSearchOnEntry()
        assertEquals("Alpha", state.input)
        assertEquals("video", state.scope)
        assertSame(timeline, state.searchTimeline)
        assertEquals(4, timeline.next)
        assertNull(state.confirmSearchFilters(Filters().set("duration_to", "60")))
        assertEquals("Alpha", state.query)
    }

    @Test fun searchEntryKeepsFirstAndActiveDraftsButRestoresFilterOnlyResults() {
        val state = FeedState().apply { search = true; input = "First" }
        state.restoreSearchOnEntry()
        assertEquals("First", state.input)
        val filters = Filters().set("duration_to", "60")
        state.applySearchFilters(filters)
        state.typing = true
        state.restoreSearchOnEntry()
        assertEquals("First", state.input)
        state.typing = false
        state.restoreSearchOnEntry()
        assertEquals("", state.input)
        assertSame(filters, state.searchFilters)
    }

    @Test fun firstBackFromRemoteSuggestionRestoresCommittedSearchAndItsGrid() {
        val state = FeedState().apply {
            search = true
            changeSearchSite(Site.R34)
            commitSearch("Alpha")
            scope = "video"
        }
        val results = state.searchResults
        val timeline = state.searchTimeline
        val grid = timeline.grid
        val videos = listOf(Video(Site.R34, "1", "Alpha", "/video/1/"))
        timeline.videos = videos
        timeline.next = 2

        for (kind in listOf("tag", "model", "category")) {
            state.input = "Beta"
            state.typing = true
            val item = DiscoveryItem("7", "Beta", "/$kind/beta/", kind)
            state.open(item)
            assertEquals(item, state.collection)
            state.back()

            assertNull(state.collection)
            assertTrue(state.search)
            assertEquals("Alpha", state.query)
            assertEquals("Alpha", state.input)
            assertFalse(state.typing)
            assertEquals("video", state.scope)
            assertSame(results, state.searchResults)
            assertSame(timeline, state.searchTimeline)
            assertSame(grid, state.searchTimeline.grid)
            assertEquals(videos, state.searchTimeline.videos)
            assertEquals(2, state.searchTimeline.next)
        }
    }

    @Test fun filterOnlyResultsRestoreAnEmptyQueryWithoutLosingFilters() {
        val state = FeedState().apply {
            search = true
            applySearchFilters(Filters().set("duration_to", "60"))
        }
        val filters = state.searchFilters
        val timeline = state.searchTimeline
        state.input = "Beta"
        state.typing = true
        state.open(DiscoveryItem("7", "Beta", "/tags/beta/", "tag"))
        state.back()

        assertEquals("", state.input)
        assertFalse(state.typing)
        assertSame(filters, state.searchFilters)
        assertSame(timeline, state.searchTimeline)
    }
}
