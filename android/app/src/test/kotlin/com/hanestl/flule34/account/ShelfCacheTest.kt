package com.hanestl.flule34.account

import com.hanestl.flule34.ProfileSlot
import com.hanestl.flule34.Site
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShelfCacheTest {
    private var now = 0L
    private val cache = ShelfCache(capacity = 2) { now }
    private val key = ShelfKey(Site.R34, "session:42", Shelf.FOLLOWING)
    private fun page(id: String) = Page(items = listOf(CollectionItem(id, id, "/$id/")))

    @Test fun foregroundAndOtherReadersUseOneRunningPreloadWithoutOwningIt() = runTest {
        val release = CompletableDeferred<Page>()
        var calls = 0
        val warm = launch(start = CoroutineStart.UNDISPATCHED) {
            cache.preload(key) { calls++; release.await() }
        }
        cache.preload(key) { error("A duplicate preload must not start") }
        fun visit() = async(start = CoroutineStart.UNDISPATCHED) {
            val pages = ShelfPages(cacheKey = key, cache = cache) { n -> calls++; page("$n") }
            pages.pageRead(1, null)()
            pages
        }
        val leaving = visit()
        val first = visit()
        val second = visit()
        leaving.cancelAndJoin()
        assertTrue(warm.isActive && first.isActive && second.isActive)
        release.complete(page("warm"))
        val visible = first.await()
        assertEquals(page("warm"), visible.content)
        assertSame(visible.content, second.await().content)
        assertFalse(visible.needsRead())
        assertEquals(1, calls)
        visible.load(1) // explicit refresh still bypasses the warm result
        assertEquals(page("1"), visible.content)
        assertEquals(2, calls)
    }

    @Test fun inFlightPlaylistDirectoryFetchesOnlyRemainingPagesOnBothSites() = runTest {
        for (site in Site.entries) {
            val k = key.copy(site = site, shelf = Shelf.PLAYLISTS)
            val release = CompletableDeferred<Page>()
            launch(start = CoroutineStart.UNDISPATCHED) { cache.preload(k) { release.await() } }
            val calls = mutableListOf<Int>()
            val pages = ShelfPages(site, k, cache) { n ->
                calls += n
                if (n == 2) page("tail") else Page()
            }
            val read = async(start = CoroutineStart.UNDISPATCHED) { pages.load(1) }
            release.complete(page("head"))
            read.await()
            assertEquals(listOf(2, 3), calls)
            assertEquals(page("head").append(page("tail")), pages.content)
            assertTrue(pages.end && !pages.needsRead())
        }
    }

    @Test fun waitingForAnIdleReadIsBoundedAndLateCompletionCannotOverwriteForeground() = runTest {
        val release = CompletableDeferred<Page>()
        val warm = launch(start = CoroutineStart.UNDISPATCHED) { cache.preload(key) { release.await() } }
        val pages = ShelfPages(cacheKey = key, cache = cache) { page("foreground") }
        pages.load(1)
        assertEquals(2_500L, testScheduler.currentTime)
        release.complete(page("late"))
        warm.join()
        assertEquals(page("foreground"), cache.lookup(key)?.content)
        assertFalse(pages.needsRead())
    }

    @Test fun cancelledOrFailedPreloadsReleaseWaitersImmediatelyForForegroundRetry() = runTest {
        for (cancel in listOf(true, false)) {
            val release = CompletableDeferred<Page>()
            val warm = launch(start = CoroutineStart.UNDISPATCHED) {
                try { cache.preload(key) { release.await() } } catch (_: java.io.IOException) { }
            }
            val pages = ShelfPages(cacheKey = key, cache = cache) { page("retry") }
            val read = async(start = CoroutineStart.UNDISPATCHED) { pages.load(1) }
            if (cancel) warm.cancelAndJoin() else release.completeExceptionally(java.io.IOException())
            read.await()
            assertEquals(0L, testScheduler.currentTime)
            assertEquals(page("retry"), pages.content)
            cache.invalidate(key.site)
        }
    }

    @Test fun oldSessionCannotAdoptOrPublishAfterInvalidationAndOtherKeysNeverWait() = runTest {
        val isolated = ShelfCache()
        val release = CompletableDeferred<Page>()
        val warm = launch(start = CoroutineStart.UNDISPATCHED) { isolated.preload(key) { release.await() } }
        val previous = ShelfPages(cacheKey = key, cache = isolated) { error("Old session must not retry") }
        val old = launch(start = CoroutineStart.UNDISPATCHED) { previous.load(1) }
        for (other in listOf(key.copy(owner = "new:42"), key.copy(owner = "session:17"),
                key.copy(site = Site.HANIME), key.copy(id = "child", path = "/child/"))) {
            val independent = ShelfPages(cacheKey = other, cache = isolated) { page("other") }
            independent.load(1)
            assertEquals("other", independent.content.items.single().id)
        }
        isolated.invalidate(key.site)
        // Simulate a same-ID account renewal before the old waiter gets scheduled.
        isolated.preload(key) { page("replacement") }
        old.join()
        assertTrue(old.isCancelled && previous.content.empty)
        assertEquals(0L, testScheduler.currentTime)
        release.complete(page("late"))
        warm.join()
        assertEquals(page("replacement"), isolated.lookup(key)?.content)
    }

    @Test fun restoredQueueRetainsEditedRangeWithoutAdoptingAnotherShelfOrCacheToken() = runTest {
        val list = key.copy(shelf = Shelf.PLAYLISTS, id = "list")
        fun video(id: String) = com.hanestl.flule34.Video(Site.R34, id, id, "")
        fun rows(vararg ids: String) = Page(videos = ids.map(::video))
        val original = ShelfPages(cacheKey = list, cache = cache) { n ->
            when (n) {
                1 -> rows("1", "2")
                2 -> rows("3", "4")
                else -> rows("5")
            }
        }
        original.load(1)
        original.load(2)
        cache.invalidate(Site.R34, Shelf.PLAYLISTS)
        original.videoRemoved(video("2"))
        original.refillVideos()
        val saved = checkNotNull(original.queueShelf())
        for (other in listOf(list.copy(owner = "another"), list.copy(id = "another"))) {
            val unrelated = ShelfPages(cacheKey = other, cache = cache) { error("unexpected read") }
            unrelated.restoreQueue(saved)
            assertEquals(0, unrelated.number)
            assertTrue(unrelated.content.empty)
        }
        cache.preload(list) { rows("newer") }
        val restored = ShelfPages(cacheKey = list, cache = cache) { n ->
            assertEquals(4, n)
            rows("2", "6")
        }
        restored.restoreQueue(saved)
        assertEquals(rows("1", "3", "4", "5"), restored.content)
        restored.load(restored.number + 1)
        assertEquals(rows("1", "3", "4", "5", "6"), restored.content)
        assertEquals(rows("newer"), cache.lookup(list)?.content)
        assertTrue(restored.needsRead())
    }

    @Test fun shelvesExpireByVolatilityWithoutDroppingVisibleRows() = runTest {
        val directory = key.copy(shelf = Shelf.PLAYLISTS)
        for ((query, lifetime) in listOf(
            key.copy(shelf = Shelf.HISTORY) to 120_000L, key.copy(shelf = Shelf.UPDATES) to 120_000L,
            key.copy(shelf = Shelf.FAVORITES) to 600_000L, key.copy(shelf = Shelf.LIKES) to 600_000L,
            key.copy(shelf = Shelf.SAVED) to 600_000L, key.copy(id = "artist") to 600_000L,
            directory.copy(id = "list") to 600_000L, directory to 1_800_000L, key to 1_800_000L,
        )) {
            now = 0
            val pages = ShelfPages(cacheKey = query, cache = cache) { page("visible") }
            pages.load(1)
            now = lifetime - 1
            assertFalse(query.toString(), pages.needsRead())
            now++
            assertTrue(query.toString(), pages.needsRead())
            assertEquals(page("visible"), cache.lookup(query)?.content)
        }
    }

    @Test fun returningUsesAllRowsAndNextPageWithoutRenewingFirstPageAge() = runTest {
        val calls = mutableListOf<Int>()
        fun visit() = ShelfPages(cacheKey = key, cache = cache) { n ->
            calls += n
            if (n <= 2) page("$n") else Page()
        }
        visit().load(1)
        now = SHELF_CACHE_MS - 1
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
        val stale = visit()
        assertTrue(stale.needsRead())
        assertEquals(third.content, stale.content)
        assertTrue(stale.end)
    }

    @Test fun staleRangeReplacesAllPagesTogetherAndContinuesAtNextOffset() = runTest {
        val original = ShelfPages(cacheKey = key, cache = cache) { page("old$it") }
        original.load(1)
        original.load(2)
        now = SHELF_CACHE_MS
        val calls = mutableListOf<Int>()
        val returned = ShelfPages(cacheKey = key, cache = cache) { n ->
            calls += n
            if (n == 2) assertEquals(original.content, cache.lookup(key)?.content)
            page("new$n")
        }
        assertEquals(original.content, returned.content)
        returned.revalidate()
        assertFalse(returned.needsRead())
        returned.load(returned.number + 1)
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf("new1", "new2", "new3"), cache.lookup(key)?.content?.items?.map { it.id })
    }

    @Test fun silentFailureAndNavigationCancellationKeepLastCompleteRange() = runTest {
        val original = ShelfPages(cacheKey = key, cache = cache) { page("old$it") }
        original.load(1)
        original.load(2)
        now = SHELF_CACHE_MS
        val returned = ShelfPages(cacheKey = key, cache = cache) { n ->
            if (n == 2) throw java.io.IOException()
            page("partial")
        }
        returned.revalidate()
        assertEquals(original.content, returned.content)
        val cancelled = ShelfPages(cacheKey = key, cache = cache) { throw kotlinx.coroutines.CancellationException() }
        assertTrue(cancelled.needsRead())
        assertEquals(original.content, cancelled.content)
        try { cancelled.load(1); fail("Expected cancellation") } catch (_: kotlinx.coroutines.CancellationException) { }
        assertEquals(original.content, cache.lookup(key)?.content)
        assertEquals(2, cache.lookup(key)?.number)
    }

    @Test fun retainedShelfCanRebuildAfterTargetedInvalidation() = runTest {
        var version = "old"
        val retained = ShelfPages(cacheKey = key, cache = cache) { page(version) }
        retained.load(1)
        cache.invalidate(key.site, key.shelf)
        assertTrue(retained.needsRead())
        version = "new"
        retained.revalidate()
        assertEquals(page("new"), retained.content)
        assertFalse(retained.needsRead())
    }

    @Test fun invalidationDuringRevalidationDoesNotPublishLateRows() = runTest {
        ShelfPages(cacheKey = key, cache = cache) { page("old") }.load(1)
        now = SHELF_CACHE_MS
        val returned = ShelfPages(cacheKey = key, cache = cache) {
            cache.invalidate(key.site)
            page("late")
        }
        returned.revalidate()
        assertNull(cache.lookup(key))
        assertEquals(page("old"), returned.content)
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
        assertEquals(page("known"), cache.lookup(lists)?.content)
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
