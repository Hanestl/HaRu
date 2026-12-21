package com.hanestl.flule34.account

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DetailSubscriptionTest {
    private val artist = CollectionItem("1", "Artist", "/models/one/")
    private val category = CollectionItem("2", "Category", "/categories/two/")
    private val absent = "/models/three/"
    private val paths = setOf(artist.path, category.path, absent)

    @Test fun oneScanResolvesArtistsAndCategoriesIncludingNegativeResults() = runTest {
        val marks = CollectionMarks()
        val pages = mutableListOf<Int>()
        marks.loadMissing(paths) { page ->
            pages.add(page)
            if (page == 1) listOf(artist, category) else emptyList()
        }
        assertEquals(listOf(1, 2), pages)
        assertEquals(true, marks.status(artist.path))
        assertEquals(true, marks.status(category.path))
        assertEquals(false, marks.status(absent))
        marks.loadMissing(paths) { error("Resolved rows must not trigger another scan") }
        assertNull(CollectionMarks().status(absent))
    }

    @Test fun retryResumesSharedCursorAndNeverReplacesNewerWrites() = runTest {
        val marks = CollectionMarks()
        val lookup = SubscriptionLookup(paths)
        val pages = mutableListOf<Int>()
        try {
            marks.loadMissing(paths, lookup) { page ->
                pages.add(page)
                if (page == 1) listOf(artist) else throw IOException("Offline")
            }
            fail("Missing page should leave remaining subscriptions unknown")
        } catch (_: IOException) { }
        assertEquals(true, marks.status(artist.path))
        assertNull(marks.status(absent))
        assertNull(marks.status(category.path))
        marks.loadMissing(paths, lookup, { true }) { page ->
            pages.add(page)
            marks.confirm(artist.path, false)
            if (page == 2) listOf(category) else emptyList()
        }
        assertEquals(listOf(1, 2, 2, 3), pages)
        assertEquals(false, marks.status(artist.path))
        assertEquals(true, marks.status(category.path))
        assertEquals(false, marks.status(absent))
    }
}
