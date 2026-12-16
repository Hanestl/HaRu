package com.hanestl.flule34

import com.hanestl.flule34.account.*
import com.hanestl.flule34.feed.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IdlePreloadTest {
    @Test fun changingOwnerDropsPrivateRowsButPreservesSelectedChannel() {
        val home = HomeNavigation()
        val sessions = mapOf(Site.HANIME to "first", Site.R34 to "same")
        val old = home.current(sessions)
        old.index = 2
        old.input = "private"
        assertSame(old, home.current(sessions.toMap()))
        val next = home.current(sessions + (Site.HANIME to "second"))
        assertEquals("", next.input)
        assertEquals(2, next.index)
        assertNotSame(old, home.current(sessions))
    }

    private val active = IdleWindow(resumed = true, focused = true)
    private val window = MutableStateFlow(active)
    private val loads = MutableStateFlow(ForegroundLoads.State())

    @Test fun waitsForQuietWindowAndYieldsToForegroundOrPause() = runTest {
        var started = 0
        var cancelled = 0
        val worker = launch {
            IdlePreloader().observe(window, loads, {}) {
                listOf(IdlePreloader.Task("home", { true }) {
                    started++
                    try { awaitCancellation() } finally { cancelled++ }
                })
            }
        }
        advanceTimeBy(2_900)
        window.value = active.copy(revision = 1)
        advanceTimeBy(2_900)
        assertEquals(0, started)
        advanceTimeBy(101)
        assertEquals(1, started)
        loads.value = ForegroundLoads.State(count = 1)
        advanceTimeBy(4_000)
        assertEquals(1, cancelled)
        assertEquals(1, started)
        loads.value = ForegroundLoads.State()
        advanceTimeBy(3_001)
        assertEquals(2, started)
        window.value = active.copy(resumed = false)
        advanceTimeBy(4_000)
        window.value = active.copy(focused = false)
        advanceTimeBy(4_000)
        window.value = active.copy(touching = true)
        advanceTimeBy(4_000)
        assertEquals(2, cancelled)
        assertEquals(2, started)
        worker.cancelAndJoin()
    }

    @Test fun serialPassThrottlesDuplicatesAndContinuesAfterFailure() = runTest {
        val calls = mutableListOf<Long>()
        val worker = launch {
            IdlePreloader { testScheduler.currentTime }.observe(window, loads, {}) {
                listOf(IdlePreloader.Task("cached", { false }) { fail() },
                    IdlePreloader.Task("failed", { true }) {
                        calls += testScheduler.currentTime
                        delay(500)
                        throw java.io.IOException()
                    },
                    IdlePreloader.Task("failed", { true }) { calls += -1L },
                    IdlePreloader.Task("other", { true }) { calls += testScheduler.currentTime })
            }
        }
        advanceTimeBy(6_000)
        window.value = active.copy(revision = 1)
        advanceTimeBy(60_000)
        assertEquals(listOf(3_000L, 4_700L), calls)
        window.value = active.copy(revision = 2)
        advanceTimeBy(5_000)
        assertEquals(listOf(3_000L, 4_700L, 69_000L, 70_700L), calls)
        worker.cancelAndJoin()
    }

    @Test fun warmHomeUsesExactFilteredTimelineAndCannotOverwriteForeground() = runTest {
        val state = FeedState()
        state.syncHomeOrientation(ContentOrientation.STRAIGHT)
        val channel = Channel("path", "/latest-updates/", "Latest")
        val listing = state.homeListing(Site.R34, channel, 1)
        assertEquals("2109", listing.filters.fields["flag1"])
        val first = Video(Site.R34, "one", "One", "")
        state.timeline(listing).acceptIdlePage(listOf(first))
        val visible = state.timeline(listing.copy(channel = channel.copy(title = "新")))
        assertEquals(listOf(first), visible.videos)
        assertEquals(2, visible.next)
        assertFalse(state.canPreload(listing))
        visible.load(1) { listOf(first.copy(id = "new")) }
        visible.acceptIdlePage(listOf(first))
        assertEquals("new", visible.videos.single().id)
        assertTrue(FeedState().canPreload(listing))
    }

    @Test fun libraryDirectoryOpensAtCachedHeadAndOnlyThenLoadsRemainingPages() = runTest {
        val cache = ShelfCache()
        val key = firstShelfKey(Site.HANIME, "session", "1", Shelf.PLAYLISTS)
        val calls = mutableListOf<Int>()
        fun page(n: Int): Page {
            calls += n
            return if (n > 2) Page() else Page(listOf(CollectionItem("$n", "item", "/$n")))
        }
        cache.preload(key) { page(1) }
        cache.preload(key) { page(1) }
        val visible = ShelfPages(Site.HANIME, key, cache) { page(it) }
        assertEquals(listOf(1), calls)
        assertEquals("1", visible.content.items.single().id)
        assertTrue(visible.needsRead())
        visible.revalidate()
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf("1", "2"), visible.content.items.map { it.id })
        assertTrue(visible.end)
        assertFalse(visible.needsRead())
    }

    @Test fun historyUsesForegroundOrderAndRejectsLateOrOtherSessionWrites() = runTest {
        val cache = ShelfCache()
        val key = firstShelfKey(Site.HANIME, "session", "1", Shelf.HISTORY)
        val foreground = ShelfKey(Site.HANIME, "session:1", Shelf.HISTORY).query(null, PlaylistFilter().historyPageOrder)
        assertEquals(foreground, key)
        cache.preload(key) { cache.invalidate(Site.HANIME); Page() }
        assertNull(cache.lookup(key))
        cache.preload(key) { Page() }
        assertFalse(ShelfPages(cacheKey = foreground, cache = cache) { error("Unexpected read") }.needsRead())
        assertNull(cache.lookup(key.copy(owner = "other:1")))
        assertNull(cache.lookup(key.copy(owner = "session:2")))
    }

    @Test fun profileNeverPublishesForAnotherOwnerOrOverANewerRead() = runTest {
        val slot = ProfileSlot("123")
        slot.preload({ true }) { Profile("456", "Other") }
        slot.preload({ true }) { slot.beginRead(); Profile("123", "Old") }
        assertFalse(slot.freshDetails())
        slot.preload({ true }) { Profile("123", "Known") }
        assertTrue(slot.freshDetails())
        slot.preload({ true }) { error("Already cached") }
        assertEquals("Known", slot.member?.name)
    }
}
