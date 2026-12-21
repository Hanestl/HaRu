package com.hanestl.flule34.feed

import com.hanestl.flule34.*
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.VerificationRequired
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FeedRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 100_000_000L
    private var owner: String? = null
    private var hidden = false
    private val listing = Listing(Site.R34, Channel("path", "/latest-updates/", "Latest"), "", Filters(), "")
    private val card = Video(Site.R34, "412", "Fixture", "https://rule34video.com/video/412/clip/")
    private fun TestScope.openStore() = PageSnapshotStore(folder.root, { owner }, { hidden }, { now }, this).apply { restore() }

    @Test fun expiredHomeIsOnlyAPreviewAndOnlyUntilThirtyMinutesFromFetch() = runTest {
        val disk = openStore()
        Timeline(listing, disk) { now }.loadPage(1, false) { FeedPage(listOf(card)) }
        advanceUntilIdle()
        now += LISTING_LIFETIME
        val restored = openStore()
        val page = Timeline(listing, restored) { now }
        assertNull(restored.publicCard(Site.R34, card.id))
        assertTrue(page.videos.isEmpty() && page.next == 1 && page.canPrefetchFirstPage)
        assertEquals(listOf(card), page.expiredPreview()?.content?.videos)
        page.loadPage(1, false) { throw IOException() }
        assertEquals(1, page.failed)
        assertNotNull(page.expiredPreview())
        hidden = true
        assertNull(page.expiredPreview())
        hidden = false
        owner = "other"
        assertNull(page.expiredPreview())
        owner = null
        now += HOME_PREVIEW_LIFETIME - LISTING_LIFETIME - 1
        assertNotNull(page.expiredPreview())
        now++
        assertNull(page.expiredPreview())
        assertNull(Timeline(listing, openStore()) { now }.expiredPreview())
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun freshRestoreThatExpiresOffscreenRevalidatesWithoutExtendingTheDeadline() = runTest {
        val disk = openStore()
        Timeline(listing, disk) { now }.loadPage(1, false) { FeedPage(listOf(card)) }
        advanceUntilIdle()
        val restored = Timeline(listing, openStore()) { now }
        assertEquals(listOf(card), restored.videos)
        now += LISTING_LIFETIME
        assertTrue(restored.expiredAtTop())
        restored.loadPage(1, false) { throw IOException() }
        assertTrue(restored.videos.isEmpty() && restored.next == 1)
        assertNotNull(restored.expiredPreview())
        now += HOME_PREVIEW_LIFETIME - LISTING_LIFETIME
        assertNull(restored.expiredPreview())
    }

    @Test fun emptyFilteredHomeDropsSnapshotWithoutEndingTheLivePage() = runTest {
        val disk = openStore()
        val page = Timeline(listing, disk) { now }
        page.loadPage(1, false) { FeedPage(listOf(card)) }
        advanceUntilIdle()
        page.loadPage(1, false) { FeedPage(emptyList(), directFailure = IOException()) }
        assertEquals(listOf(card), page.videos)
        assertNotNull(disk.publicCard(Site.R34, card.id))
        page.loadPage(1, false) { FeedPage(emptyList(), setOf("filtered")) }
        assertTrue(page.videos.isEmpty() && page.more && page.next == 2)
        assertNull(disk.publicCard(Site.R34, card.id))
        advanceUntilIdle()
        assertTrue(Timeline(listing, openStore()) { now }.videos.isEmpty())
        assertEquals(0L, disk.diskBytes())
    }

    @Test fun emptyIdleRefreshAndDirectoryCannotResurrectOlderHeads() = runTest {
        val disk = openStore()
        Timeline(listing, disk) { now }.loadPage(1, false) { FeedPage(listOf(card)) }
        val directory = DirectoryCache(disk).get("tag", "", 0)
        directory.accept(1, listOf(DiscoveryItem("7", "art", "/tags/art/", "tag")), true)
        advanceUntilIdle()
        assertEquals(2, folder.root.listFiles()!!.size)
        now += LISTING_LIFETIME
        val feed = FeedState(disk = disk)
        assertNotNull(feed.timeline(listing).expiredPreview())
        feed.acceptPreload(listing, FeedPage(emptyList()))
        directory.accept(1, emptyList(), true)
        advanceUntilIdle()
        assertEquals(0L, disk.diskBytes())
        assertNull(Timeline(listing, openStore()) { now }.expiredPreview())
        assertTrue(DirectoryCache(openStore()).get("tag", "", 0).results.isEmpty())
    }

    @Test fun verifyRetriesOnlyTheInterruptedPageAndOnlyOnce() = runTest {
        val page = Timeline()
        page.loadPage(1, false) { FeedPage(listOf(card)) }
        page.loadPage(2, false) { throw VerificationRequired(Site.R34.base) }
        val resume = page.retryAfterVerification()
        resume()
        resume()
        assertTrue(page.pending && !page.refresh)
        assertEquals(1, page.retry)
        assertEquals(2, page.next)
        assertEquals(listOf(card), page.videos)
        page.loadPage(page.next, false) { throw VerificationRequired(Site.R34.base) }
        resume()
        assertEquals(2, page.failed)
        assertFalse(page.pending)
    }

    @Test fun clearDuringReadDiscardsLateSuccessEvenBeforeRecomposition() = runTest {
        val disk = openStore()
        val page = Timeline(listing, disk) { now }
        page.loadPage(1, false) {
            disk.clear()
            FeedPage(listOf(card))
        }
        assertTrue(page.videos.isEmpty() && !page.busy && page.next == 1)
        assertEquals(0L, disk.diskBytes())
    }

    @Test fun clearingOrChangingIdentityRetiresThePendingVerificationAndPreview() = runTest {
        val disk = openStore()
        Timeline(listing, disk) { now }.loadPage(1, false) { FeedPage(listOf(card)) }
        advanceUntilIdle()
        now += LISTING_LIFETIME
        val state = FeedState(disk = disk)
        val page = state.timeline(listing)
        assertNotNull(page.expiredPreview())
        page.loadPage(1, false) { throw VerificationRequired(Site.R34.base) }
        val resume = page.retryAfterVerification()
        hidden = true
        assertNotSame(page, state.timeline(listing))
        hidden = false
        disk.clear()
        resume()
        assertNull(page.expiredPreview())
        assertFalse(page.pending)
        assertNotSame(page, state.timeline(listing))
    }
}
