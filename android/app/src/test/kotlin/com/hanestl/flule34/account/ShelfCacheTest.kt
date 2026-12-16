package com.hanestl.flule34.account

import com.hanestl.flule34.ProfileSlot
import com.hanestl.flule34.Site
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ShelfCacheTest {
    private var now = 0L
    private val cache = ShelfCache(capacity = 2) { now }
    private val key = ShelfKey(Site.R34, "session:42", Shelf.FOLLOWING)
    private fun page(id: String) = Page(items = listOf(CollectionItem(id, id, "/$id/")))

    @Test fun returningUsesAllRowsAndNextPageWithoutRenewingFirstPageAge() = runTest {
        val calls = mutableListOf<Int>()
        fun visit() = ShelfPages(cacheKey = key, cache = cache) { n ->
            calls += n
            if (n <= 2) page("$n") else Page()
        }
        visit().load(1)
        now = ACCOUNT_CACHE_MS - 1
        val second = visit()
        assertFalse(second.needsRead())
        second.load(second.number + 1)
        val third = visit()
        assertEquals(listOf("1", "2"), third.content.items.map { it.id })
        third.load(third.number + 1)
        assertTrue(visit().end)
        assertEquals(listOf(1, 2, 3), calls)
        now++
        assertTrue(third.needsRead())
        assertTrue(visit().needsRead())
    }

    @Test fun remoteOrderOwnerSiteAndChildDoNotShareResults() = runTest {
        val history = key.copy(site = Site.HANIME, shelf = Shelf.HISTORY, historyOrder = PlaylistOrder.SOURCE)
        ShelfPages(cacheKey = history, cache = cache) { Page() }.load(1)
        assertFalse(ShelfPages(cacheKey = history, cache = cache) { error("Unexpected fetch") }.needsRead())
        assertNull(cache.lookup(history.copy(site = Site.R34)))
        assertNull(cache.lookup(history.copy(owner = "session:73")))
        assertNull(cache.lookup(history.copy(owner = "new:42")))
        assertNull(cache.lookup(history.copy(historyOrder = PlaylistOrder.VIEWS)))
        val artist = key.copy(site = Site.HANIME)
        val row = CollectionItem("1", "First", "")
        val child = artist.query(row, null)
        ShelfPages(cacheKey = child, cache = cache) { page("a") }.load(1)
        assertNull(cache.lookup(artist))
        assertNull(cache.lookup(artist.query(row.copy(name = "Other"), null)))
        assertEquals(child, artist.query(row.copy(image = "art"), null))
    }

    @Test fun lruAndSiteInvalidationPreserveUnrelatedEntries() = runTest {
        val favorites = key.copy(shelf = Shelf.FAVORITES)
        val other = key.copy(site = Site.HANIME)
        for (k in listOf(favorites, key)) ShelfPages(cacheKey = k, cache = cache) { Page() }.load(1)
        assertNotNull(cache.lookup(favorites))
        ShelfPages(cacheKey = other, cache = cache) { Page() }.load(1)
        assertNull(cache.lookup(key))
        cache.invalidate(Site.R34, Shelf.FOLLOWING)
        assertNotNull(cache.lookup(favorites))
        cache.invalidate(Site.R34)
        assertNull(cache.lookup(favorites))
        assertNotNull(cache.lookup(other))
    }

    @Test fun mutationDuringReadAndOlderRefreshCannotResurrectData() = runTest {
        val favorites = key.copy(shelf = Shelf.FAVORITES)
        ShelfPages(cacheKey = favorites, cache = cache) {
            cache.invalidate(Site.R34, Shelf.FAVORITES)
            page("removed")
        }.load(1)
        assertNull(cache.lookup(favorites))
        ShelfPages(cacheKey = key, cache = cache) {
            ShelfPages(cacheKey = key, cache = cache) { page("new") }.load(1)
            page("old")
        }.load(1)
        assertEquals(page("new"), cache.lookup(key)?.content)
    }

    @Test fun failedDirectoryRefreshKeepsVisibleRowsButDoesNotCachePartialResults() = runTest {
        val lists = key.copy(shelf = Shelf.PLAYLISTS)
        var failRefresh = false
        val pages = ShelfPages(Site.R34, lists, cache) { n ->
            if (n == 1) page(if (failRefresh) "partial" else "known")
            else if (failRefresh) throw java.io.IOException() else Page()
        }
        pages.load(1)
        failRefresh = true
        try { pages.load(1); fail("Expected failure") } catch (_: java.io.IOException) { }
        assertEquals(page("known"), pages.content)
        assertTrue(pages.needsRead())
        assertNull(cache.lookup(lists))
    }

    @Test fun profileDetailsAndPublicCountExpireIndependentlyAndRejectLateReads() {
        val slot = ProfileSlot("42") { now }
        slot.update(Profile("42", "42"))
        assertFalse(slot.freshDetails())
        slot.update(Profile("42", "Known"))
        assertTrue(slot.freshDetails())
        assertFalse(slot.freshCount())
        now++
        slot.updateSubscriberCount("42", 0L)
        now = ACCOUNT_CACHE_MS
        assertFalse(slot.freshDetails())
        assertTrue(slot.freshCount())
        val late = slot.beginRead()
        slot.invalidate()
        slot.update(Profile("42", "Old", subscriberCount = 3L), late)
        assertFalse(slot.freshDetails())
        assertFalse(slot.freshCount())
        assertEquals(Profile("42", "Known", subscriberCount = 0L), slot.member)
    }
}
