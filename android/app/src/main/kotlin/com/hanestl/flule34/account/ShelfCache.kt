package com.hanestl.flule34.account

import com.hanestl.flule34.Site

internal const val ACCOUNT_CACHE_MS = 120_000L
internal fun accountClockMs(): Long = System.nanoTime() / 1_000_000L

// Only remote query inputs belong here. Local filters are applied to the restored rows.
internal data class ShelfKey(
    val site: Site, val owner: String, val shelf: Shelf,
    val id: String? = null, val path: String? = null, val artist: String? = null,
    val historyOrder: PlaylistOrder? = null,
) {
    fun query(child: CollectionItem?, order: PlaylistOrder?) = copy(
        id = child?.id, path = child?.path, historyOrder = order,
        artist = child?.name.takeIf { site == Site.HANIME && shelf == Shelf.FOLLOWING },
    )
}

internal class ShelfCache(private val capacity: Int = 16, private val clock: () -> Long = ::accountClockMs) {
    // A refresh replaces the entry before it suspends. Neither an invalidated nor an evicted
    // reader can repopulate the map by finishing late. Entries hold data only, never UI closures.
    class Entry {
        var content = Page()
        var number = 0
        var end = false
        var loadedAt = 0L
    }

    private val entries = LinkedHashMap<ShelfKey, Entry>(capacity, .75f, true)

    @Synchronized fun lookup(key: ShelfKey): Entry? = entries[key]?.takeIf {
        it.number > 0 && clock() - it.loadedAt in 0L until ACCOUNT_CACHE_MS
    }

    @Synchronized fun begin(key: ShelfKey): Entry {
        val entry = Entry()
        entries[key] = entry
        if (entries.size > capacity) entries.remove(entries.keys.first())
        return entry
    }

    @Synchronized fun publish(entry: Entry, content: Page, number: Int, end: Boolean) {
        // Appending does not extend the lifetime of the first page.
        if (entry.number == 0) entry.loadedAt = clock()
        entry.content = content
        entry.number = number
        entry.end = end
    }

    @Synchronized fun invalidate(site: Site, shelf: Shelf? = null) {
        entries.keys.removeAll { it.site == site && (shelf == null || it.shelf == shelf) }
    }
}

internal val libraryCache = ShelfCache()
internal fun invalidateShelfCache(site: Site, shelf: Shelf? = null) = libraryCache.invalidate(site, shelf)
