package com.hanestl.flule34

import com.hanestl.flule34.account.*
import com.hanestl.flule34.feed.*
import com.hanestl.flule34.network.DiscoveryItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PageSnapshotsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000_000_000L
    private var user: String? = "710"
    private var hidden = false
    private val card = Video(Site.R34, "412", "Example", "https://rule34video.com/video/412/clip/",
        "https://rule34video.com/contents/videos_screenshots/412/preview.jpg", "1:12", "artist",
        preview = "https://cdn.example.com/not-public.mp4")
    private val listing = Listing(Site.R34, Channel("path", "/latest-updates/", "Latest"), "", Filters(), "")
    private fun TestScope.disk() = PageSnapshotStore(tmp.root, { user }, { hidden }, { now }, this).apply { restore() }

    @Test fun noForeignCredentialsQueryTokensPortsOrMediaUrlsInPageSnapshots() {
        fun accepted(row: Video) = runCatching {
            sanitizedHead(row.site, "site-owner-home-1", PageHead(Page(videos = listOf(row))))
        }.isSuccess
        assertTrue(accepted(card))
        for (bad in listOf(
            card.url + "?token=private", card.url + "#fragment", card.url.replace("412", "814"),
            card.url.replace("//", "//name@"), card.url.replace("//", "//name:pwd@"),
            card.url.replace(".com/", ".com:8443/"), card.url.replace(".com/", ".example/"),
            card.url.replace("https:", "http:"), card.url.replace("clip", "clip%3Fx=token"),
        )) assertFalse(accepted(card.copy(url = bad)))
        val han = card.copy(site = Site.HANIME, url = "/watch?v=412")
        assertTrue(accepted(han))
        assertFalse(accepted(han.copy(url = "/watch?v=412&session=private")))
        assertFalse(accepted(han.copy(url = "/watch?v=412&v=412")))
    }

    @Test fun restartRestoresHomeAndDirectoryWithoutStreamOrQueryData() = runTest {
        val storage = disk()
        val timeline = Timeline(listing, storage) { now }
        timeline.load(1) { n -> if (n == 1) listOf(card) else emptyList() }
        val tag = DiscoveryItem("7", "art", "/tags/art/", "tag")
        DirectoryCache(storage).get("tag", "", 0).accept(1, listOf(tag), true)
        DirectoryCache(storage).get("tag", "user-query", 0).accept(1, listOf(tag.copy(title = "hidden search")), false)
        assertNull(storage.homeKey(listing.copy(query = "user-query")))
        assertNull(storage.homeKey(listing.copy(channel = Channel("following", "1", "Follow"))))
        advanceUntilIdle()
        assertEquals(2, tmp.root.listFiles()!!.size)
        tmp.root.listFiles()!!.forEach {
            val text = it.readText()
            assertFalse(text.contains("not-public"))
            assertFalse(text.contains("hidden search"))
        }
        val restored = disk()
        assertEquals(listOf(card.copy(preview = "")), Timeline(listing, restored) { now }.videos)
        assertEquals(card.title, restored.publicCard(Site.R34, card.id)?.title)
        assertEquals(listOf(tag), DirectoryCache(restored).get("tag", "", 0).results)
        now += LISTING_LIFETIME
        assertTrue(timeline.expiredAtTop())
        assertTrue(Timeline(listing, restored) { now }.videos.isEmpty())
        now += DIRECTORY_LIFETIME
        assertTrue(DirectoryCache(restored).get("tag", "", 0).results.isEmpty())
    }

    @Test fun shelfColdStartIsPartitionedByAccountAndNeverStoresHistoryOrSignedImages() = runTest {
        val cache = ShelfCache().apply { snapshots = disk() }
        val favorites = firstShelfKey(Site.R34, "first", user!!, Shelf.FAVORITES)
        val history = firstShelfKey(Site.R34, "first", user!!, Shelf.HISTORY)
        val subscriptions = firstShelfKey(Site.HANIME, "other", user!!, Shelf.FOLLOWING)
        val item = CollectionItem("Artist", "Artist", "")
        cache.preload(favorites) { Page(videos = listOf(card.copy(thumbnail = card.thumbnail + "?sig=private"))) }
        cache.preload(history) { Page(videos = listOf(card)) }
        cache.preload(subscriptions) { Page(items = listOf(item)) }
        advanceUntilIdle()
        assertEquals(2, tmp.root.listFiles()!!.size)
        val restarted = ShelfCache().apply { snapshots = disk() }
        val newKey = favorites.copy(owner = "second:$user")
        val rows = requireNotNull(restarted.lookup(newKey))
        assertTrue(restarted.fresh(newKey, rows))
        assertEquals("", rows.content.videos.single().thumbnail)
        assertNull(restarted.lookup(history))
        assertEquals(item, restarted.lookup(subscriptions)?.content?.items?.single())
        user = "999"
        assertNull(restarted.lookup(favorites.copy(owner = "third:999")))
        assertNull(restarted.lookup(favorites))
        user = "710"
        restarted.invalidate(Site.R34, Shelf.FAVORITES)
        advanceUntilIdle()
        val after = ShelfCache().apply { snapshots = disk() }
        assertNull(after.lookup(favorites))
        assertNotNull(after.lookup(subscriptions))
    }

    @Test fun noPrivateSnapshotsAndNoLateRepopulationAfterClear() = runTest {
        val store = disk()
        val key = store.homeKey(listing)
        val head = PageHead(Page(videos = listOf(card)))
        val token = store.generation
        hidden = true
        store.save(key, head, token)
        assertNull(store.homeKey(listing))
        hidden = false
        store.save(key, head, token)
        store.clear()
        store.save(key, head, token)
        advanceUntilIdle()
        assertEquals(0L, store.diskBytes())
        assertNull(store.publicCard(Site.R34, card.id))
        store.save(key, head, store.generation)
        advanceUntilIdle()
        assertTrue(store.diskBytes() > 0L)
        tmp.root.listFiles()!!.single().writeText("broken")
        assertNull(disk().lookup(key, LISTING_LIFETIME))
    }

    @Test fun accountChangeDuringIOAndLateResultsCannotReviveOldContent() = runTest {
        val storage = disk()
        val cache = ShelfCache().apply { snapshots = storage }
        val key = firstShelfKey(Site.R34, "first", user!!, Shelf.FAVORITES)
        val first = cache.begin(key)
        val oldTimeline = Timeline(listing, storage) { now }
        cache.invalidate(Site.R34)
        user = "815"
        assertNull(cache.publish(key, first, Page(videos = listOf(card)), 1, true, true))
        oldTimeline.acceptIdlePage(listOf(card))
        oldTimeline.saveIdle()
        advanceUntilIdle()
        assertEquals(0L, storage.diskBytes())
        assertNull(disk().publicCard(Site.R34, card.id))
    }

    @Test fun searchExpiresInMemoryAndRefreshFailureKeepsVisibleRows() = runTest {
        val storage = disk()
        val search = Timeline(listing.copy(query = "example"), storage) { now }
        search.load(1) { n -> if (n == 1) listOf(card) else emptyList() }
        now += LISTING_LIFETIME
        assertTrue(search.expiredAtTop())
        search.load(1) { throw java.io.IOException() }
        assertEquals(listOf(card), search.videos)
        assertEquals(1, search.failed)
        advanceUntilIdle()
        assertEquals(0L, storage.diskBytes())
    }
}
