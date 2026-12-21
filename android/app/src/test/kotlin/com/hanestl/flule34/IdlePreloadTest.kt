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

    @Test fun foregroundRateLimitPausesOnlyThatSiteAndNeverShortensALongerHold() = runTest {
        val loader = IdlePreloader { testScheduler.currentTime }
        val seen = mutableListOf<Site>()
        loader.rateLimited(Site.HANIME, 180_000L)
        loader.rateLimited(Site.HANIME, null)
        val worker = launch {
            loader.observe(window, loads, {}) {
                Site.entries.map { site -> IdlePreloader.Task(site, { true }, site) { seen.add(site) } }
            }
        }
        advanceTimeBy(130_000L)
        loads.value = ForegroundLoads.State(revision = 1)
        advanceTimeBy(5_000L)
        assertEquals(listOf(Site.R34, Site.R34), seen)
        advanceTimeBy(50_000L)
        loads.value = ForegroundLoads.State(revision = 2)
        advanceTimeBy(5_000L)
        assertEquals(Site.HANIME, seen.last())
        worker.cancelAndJoin()
    }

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
        advanceTimeBy(1_400)
        loads.value = ForegroundLoads.State(revision = 1)
        advanceTimeBy(1_400)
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
        loads.value = ForegroundLoads.State(streaming = true)
        window.value = active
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
                        throw IllegalStateException()
                    },
                    IdlePreloader.Task("failed", { true }) { calls += -1L },
                    IdlePreloader.Task("other", { true }) { calls += testScheduler.currentTime })
            }
        }
        advanceTimeBy(6_000)
        loads.value = ForegroundLoads.State(revision = 1)
        advanceTimeBy(60_000)
        assertEquals(listOf(1_500L, 3_200L), calls)
        loads.value = ForegroundLoads.State(revision = 2)
        advanceTimeBy(5_000)
        assertEquals(listOf(1_500L, 3_200L, 67_500L, 69_200L), calls)
        worker.cancelAndJoin()
    }

    @Test fun subscriptionsGoFirstAndOnlyTheLimitedSiteBacksOff() = runTest {
        val calls = mutableListOf<String>()
        val worker = launch {
            IdlePreloader { testScheduler.currentTime }.observe(window, loads, {}) {
                buildList {
                    for (site in Site.entries) {
                        for (label in listOf("other", "subscriptions", "more")) {
                            val priority = if (label == "subscriptions") IdlePreloader.Priority.SUBSCRIPTIONS
                                else IdlePreloader.Priority.OTHER
                            add(IdlePreloader.Task(site to label, { true }, site, priority) {
                                calls += "$site-$label"
                                if (site == Site.R34) throw com.hanestl.flule34.network.HttpFailure(429)
                            })
                        }
                    }
                }
            }
        }
        advanceTimeBy(10_000)
        assertEquals(listOf("R34-subscriptions", "HANIME-subscriptions", "HANIME-other", "HANIME-more"), calls)
        advanceTimeBy(60_000)
        loads.value = ForegroundLoads.State(revision = 1)
        advanceTimeBy(10_000)
        assertEquals(1, calls.count { it.startsWith("R34") })
        assertEquals(2, calls.count { it == "HANIME-subscriptions" })
        worker.cancelAndJoin()
    }

    @Test fun videoAndForegroundCallsHavePriorityEvenWhenNetworkLooksQuiet() = runTest {
        var started = 0
        var cancelled = 0
        val worker = launch {
            IdlePreloader().observe(window, loads, {}) {
                listOf(IdlePreloader.Task("x", { true }) {
                    started++
                    try { awaitCancellation() } finally { cancelled++ }
                })
            }
        }
        advanceTimeBy(1_501)
        loads.value = ForegroundLoads.State(streaming = true)
        advanceTimeBy(5_000)
        assertEquals(1, cancelled)
        assertEquals(1, started)
        loads.value = ForegroundLoads.State()
        advanceTimeBy(1_501)
        loads.value = ForegroundLoads.State(revision = 2)
        advanceTimeBy(1_400)
        assertEquals(2, started)
        assertEquals(2, cancelled)
        advanceTimeBy(101)
        assertEquals(3, started)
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

    @Test fun longQuietWindowRechecksOnlyDueProfilesWithoutReplayingAllLists() = runTest {
        var lists = 0
        var profiles = 0
        val slot = ProfileSlot("42", clock = { testScheduler.currentTime })
        val worker = launch {
            IdlePreloader { testScheduler.currentTime }.observe(window, loads, {}) {
                listOf(
                    IdlePreloader.Task("list", { true }) { lists++ },
                    IdlePreloader.Task(slot.warmKey, { !slot.ready(Site.R34) }, Site.R34,
                        IdlePreloader.Priority.PROFILES, { slot.refreshIn(Site.R34) }) {
                        slot.preload({ true }) { profiles++; Profile("42", "Member") }
                    },
                )
            }
        }
        advanceTimeBy(1_501)
        assertEquals(1, profiles)
        assertEquals(0, lists)
        advanceTimeBy(ACCOUNT_CACHE_MS)
        assertEquals(2, profiles)
        assertEquals(1, lists)
        window.value = IdleWindow()
        advanceTimeBy(ACCOUNT_CACHE_MS * 3)
        assertEquals(2, profiles)
        worker.cancelAndJoin()
    }
}
