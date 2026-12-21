package com.hanestl.flule34.account

import com.hanestl.flule34.PageSnapshotStore
import com.hanestl.flule34.Site
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal const val ACCOUNT_CACHE_MS = 120_000L
internal const val SHELF_CACHE_MS = 30 * 60_000L
private const val VIDEO_SHELF_CACHE_MS = 10 * 60_000L
internal fun accountClockMs(): Long = System.nanoTime() / 1_000_000L

internal fun libraryShelves(site: Site) = if (site == Site.HANIME) {
    listOf(Shelf.HISTORY, Shelf.PLAYLISTS, Shelf.FOLLOWING, Shelf.LIKES, Shelf.SAVED)
} else listOf(Shelf.HISTORY, Shelf.PLAYLISTS, Shelf.FOLLOWING, Shelf.FAVORITES)

internal fun firstShelfKey(site: Site, session: String, owner: String, shelf: Shelf) =
    ShelfKey(site, "$session:$owner", shelf, historyOrder = if (site == Site.HANIME && shelf == Shelf.HISTORY) {
        PlaylistFilter().historyPageOrder
    } else null)

// Only remote query inputs belong here. Local filters are applied to the restored rows.
internal data class ShelfKey(
    val site: Site, val owner: String, val shelf: Shelf,
    val id: String? = null, val path: String? = null, val artist: String? = null,
    val historyOrder: PlaylistOrder? = null,
) {
    // Directories change less often than their contents. History and updates can change on every visit.
    val freshnessMs: Long get() = when (shelf) {
        Shelf.HISTORY, Shelf.UPDATES -> ACCOUNT_CACHE_MS
        Shelf.FOLLOWING, Shelf.PLAYLISTS -> if (id == null) SHELF_CACHE_MS else VIDEO_SHELF_CACHE_MS
        Shelf.FAVORITES, Shelf.LIKES, Shelf.SAVED -> VIDEO_SHELF_CACHE_MS
    }

    fun query(child: CollectionItem?, order: PlaylistOrder?) = copy(
        id = child?.id, path = child?.path, historyOrder = order,
        artist = child?.name.takeIf { site == Site.HANIME && shelf == Shelf.FOLLOWING },
    )
}

internal class ShelfCache(private val capacity: Int = 32, private val clock: () -> Long = ::accountClockMs) {
    // Identity is the write token. Keep the previous snapshot readable during a refresh,
    // including when navigation cancels its coroutine before the replacement arrives.
    data class Entry(
        val content: Page = Page(), val number: Int = 0, val end: Boolean = false,
        val loadedAt: Long? = null,
    )

    @Volatile internal var snapshots: PageSnapshotStore? = null
    private val entries = LinkedHashMap<ShelfKey, Entry>(capacity, .75f, true)
    private class Pending(val token: Entry) {
        val done = CompletableDeferred<Unit>()
        var published: Entry? = null
    }
    private val pending = mutableMapOf<ShelfKey, Pending>()

    @Synchronized fun lookup(key: ShelfKey): Entry? {
        if (key !in entries) snapshots?.shelf(key, clock())?.let { saved ->
            begin(key)
            entries[key] = saved
        }
        return entries[key]?.takeIf { it.number > 0 }
    }

    // Observe publication time only. Navigation owns the random session key; never expose
    // account data or offer a way to fetch content across cache partitions.
    @androidx.annotation.VisibleForTesting
    @Synchronized internal fun firstPageStamp(site: Site, shelf: Shelf): Long? =
        entries.entries.singleOrNull { (key, _) ->
            key.site == site && key.shelf == shelf && key.id == null && key.path == null
        }?.value?.loadedAt

    // A retained page may refresh after its old snapshot was invalidated or evicted.
    @Synchronized fun isCurrent(key: ShelfKey, token: Entry) = entries[key] === token

    fun fresh(key: ShelfKey, entry: Entry): Boolean =
        entry.loadedAt?.let { clock() - it in 0L until key.freshnessMs } == true

    // Never replace a retained range or extend its TTL from just the first page.
    suspend fun preload(key: ShelfKey, fetch: suspend () -> Page) {
        val request = synchronized(this) {
            if (lookup(key) != null || key in pending) return
            Pending(begin(key)).also { pending[key] = it }
        }
        try {
            val batch = fetch()
            val first = Page().append(batch)
            currentCoroutineContext().ensureActive()
            publish(key, request.token, first, 1, first.empty && !batch.filteredOut, refresh = true)
        } finally {
            synchronized(this) { if (pending[key] === request) pending.remove(key) }
            // A failed or cancelled producer releases the reader to try its own foreground request.
            request.done.complete(Unit)
        }
    }

    // For the first visible read only. Return a fresh snapshot or atomically take the write
    // token for a foreground fetch. A cancelled reader never cancels the preload or its peers.
    suspend fun initialRead(key: ShelfKey): Entry {
        val request = synchronized(this) {
            lookup(key)?.takeIf { fresh(key, it) }?.let { return it }
            pending[key] ?: return begin(key)
        }
        withTimeoutOrNull(2_500L) { request.done.await() }
        currentCoroutineContext().ensureActive()
        return synchronized(this) {
            // A new login can reuse the same owner and key before this waiter resumes.
            request.published?.takeIf { isCurrent(key, it) && fresh(key, it) }?.let { return it }
            if (!isCurrent(key, request.token)) throw CancellationException("Shelf read superseded")
            begin(key)
        }
    }

    @Synchronized fun begin(key: ShelfKey): Entry {
        val entry = entries[key]?.copy(loadedAt = null) ?: Entry()
        entries[key] = entry
        pending.remove(key)?.done?.complete(Unit)
        if (entries.size > capacity) {
            val oldest = entries.keys.first()
            entries.remove(oldest)
            pending.remove(oldest)?.done?.complete(Unit)
        }
        return entry
    }

    @Synchronized fun publish(key: ShelfKey, expected: Entry, content: Page, number: Int, end: Boolean,
                              refresh: Boolean): Entry? {
        // A late read cannot resurrect an invalidated, replaced or evicted snapshot.
        if (entries[key] !== expected) return null
        val next = Entry(content, number, end, if (refresh) clock() else expected.loadedAt)
        entries[key] = next
        pending[key]?.published = next
        if (refresh) snapshots?.saveShelf(key, next)
        return next
    }

    @Synchronized fun invalidate(site: Site, shelf: Shelf? = null) {
        snapshots?.invalidate(site, shelf)
        entries.keys.removeAll { it.site == site && (shelf == null || it.shelf == shelf) }
        for (key in pending.keys.filterNot(entries::containsKey)) pending.remove(key)?.done?.complete(Unit)
    }
}

internal val libraryCache = ShelfCache()
internal fun invalidateShelfCache(site: Site, shelf: Shelf? = null) = libraryCache.invalidate(site, shelf)
