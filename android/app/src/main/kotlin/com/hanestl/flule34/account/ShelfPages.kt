package com.hanestl.flule34.account

import androidx.compose.runtime.*
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.translate.TranslationQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// A live queue can outlast an invalidated cache entry. Retain only its rows and cursor,
// never the fetch callback or a reference to the previous Activity.
internal data class QueueShelf(
    val key: ShelfKey, val content: Page, val number: Int, val end: Boolean,
    val removed: Set<String>, val entry: ShelfCache.Entry?,
)

internal class ShelfPages(
    private val playlistSite: Site? = null, private val cacheKey: ShelfKey? = null,
    private val cache: ShelfCache = libraryCache, private val fetch: suspend (Int) -> Page,
) {
    private var entry = cacheKey?.let(cache::lookup)

    fun needsRead(): Boolean {
        if (needsRefill) return false
        if (number == 0) return true
        val key = cacheKey ?: return false
        val current = cache.lookup(key) ?: return true
        return current !== entry || !cache.fresh(key, current) || (playlistSite != null && !end)
    }

    private fun publish(refresh: Boolean) {
        val key = cacheKey ?: return
        entry = cache.publish(key, entry ?: return, content, number, end, refresh)
    }

    // Rebuild the visible range separately. Replacing page one alone would drop the
    // scroll anchor and invalidate the next offset when the remote order changes.
    suspend fun revalidate() {
        appending = false
        val key = checkNotNull(cacheKey)
        // Idle loading caches only the directory head. Complete it on a foreground visit,
        // preserving the usual all-or-nothing publication and never replaying page one.
        val head = entry?.takeIf {
            playlistSite != null && !it.end && cache.fresh(key, it) && cache.isCurrent(key, it)
        }
        val token = cache.begin(key)
        entry = token
        val updated = ShelfPages(playlistSite) { page ->
            if (page == 1 && head != null) head.content else fetch(page)
        }
        try {
            do {
                updated.load(updated.number + 1)
                if (!cache.isCurrent(key, token)) return
            } while (!updated.end && updated.number < number)
        } catch (e: java.io.IOException) {
            // A preloaded directory head is not a complete fallback. Expose the read retry
            // even if the head has expired or a previous completion attempt failed.
            if (playlistSite != null && !end) throw e
            if (e is AccountError && e.label != R.string.account_failure) throw e
            return // Keep the last complete range and retry on the next visit.
        }
        val next = cache.publish(key, token, updated.content, updated.number, updated.end, refresh = true) ?: return
        entry = next
        content = next.content
        number = next.number
        end = next.end
        clearRemovals()
    }

    // Keep the sorted grid stable while a subscription detail replaces the directory UI.
    val subscriptionStamps by lazy { mutableStateMapOf<String, SubscriptionStamp>() }
    var stampSession: SubscriptionActivityCache.Session? = null

    fun restoreStamps(restored: Map<String, SubscriptionStamp>, now: Long, sameGeneration: Boolean) {
        // A detail visit can interrupt a scan before the final cache write.
        val stamps = subscriptionStamps
        if (!sameGeneration) stamps.clear()
        else stamps.keys.removeAll(stamps.filterValues { !it.fresh(now) }.keys)
        for ((id, stamp) in restored) {
            if (stamp.checked > (stamps[id]?.checked ?: Long.MIN_VALUE)) stamps[id] = stamp
        }
    }

    var content by mutableStateOf(entry?.content ?: Page())
    var number by mutableIntStateOf(entry?.number ?: 0)
        private set
    var end by mutableStateOf(entry?.end ?: false)
        private set
    // Keep the kind of the last read until retry, including after a failed append.
    var appending by mutableStateOf(false)
        private set

    private var removedSubscription by mutableStateOf<String?>(null)
    private val removedVideos = mutableSetOf<String>()
    private var pendingVideo by mutableStateOf<String?>(null)
    val needsSubscriptionRefill: Boolean get() = removedSubscription != null
    val needsRefill: Boolean get() = needsSubscriptionRefill || pendingVideo != null

    fun queueShelf(): QueueShelf? = cacheKey?.let {
        QueueShelf(it, content, number, end, removedVideos.toSet(), entry)
    }

    fun restoreQueue(shelf: QueueShelf) {
        if (shelf.key != cacheKey) return
        content = shelf.content
        number = shelf.number
        end = shelf.end
        removedVideos.addAll(shelf.removed)
        // Never adopt a newer cache token for an old range.
        entry = shelf.entry
    }

    private fun clearRemovals() {
        removedSubscription = null
        pendingVideo = null
        removedVideos.clear()
    }

    fun videoRemoved(video: Video) {
        removedVideos.add(video.id)
        content = content.copy(videos = content.videos.filterNot { it.id == video.id })
        if (!end && number > 0) pendingVideo = video.id
    }

    // R34 identifies a subscription by its profile path. Hanime links can be missing
    // or shared by different artists, including in snapshots from older versions.
    private fun CollectionItem.subscriptionKey() = if (path.isBlank() || path.startsWith("/search")) id else path

    fun subscriptionRemoved(item: CollectionItem) {
        subscriptionStamps.remove(item.id)
        val key = item.subscriptionKey()
        content = content.copy(items = content.items.filterNot { it.subscriptionKey() == key })
        if (!end && number > 0) removedSubscription = key
    }

    suspend fun refillSubscriptions() {
        val removed = removedSubscription ?: return
        refill<CollectionItem>({ removedSubscription == removed }, { it.items }, { rows -> content.copy(items = rows) },
            { it.subscriptionKey() }, { it.subscriptionKey() == removed })
        if (removedSubscription == removed) removedSubscription = null
    }

    suspend fun refillVideos() {
        val removed = pendingVideo ?: return
        refill<Video>({ pendingVideo == removed }, { it.videos }, { rows -> content.copy(videos = rows) },
            { it.id }, { it.id in removedVideos })
        if (pendingVideo == removed) pendingVideo = null
    }

    // Deleting a row shifts the first unseen row onto the last loaded page. Commit the
    // offset only after both reads succeed, so retry never skips a shifted row.
    private suspend fun <T> refill(current: () -> Boolean, select: (Page) -> List<T>,
                                   replace: (List<T>) -> Page, key: (T) -> String, removed: (T) -> Boolean) {
        appending = false
        val boundaryPage = number
        val existing = select(content)
        fun merge(batch: List<T>) = (existing + batch.filterNot(removed)).distinctBy(key)
        val boundary = select(fetch(boundaryPage))
        currentCoroutineContext().ensureActive()
        if (!current() || number != boundaryPage) return
        var rows = merge(boundary)
        var lastPage = boundaryPage
        // A nonempty duplicate boundary may be stale. Probe once, never scan unbounded pages.
        if (boundary.isNotEmpty() && rows.size == existing.size) {
            lastPage++
            rows = merge(select(fetch(lastPage)))
        }
        currentCoroutineContext().ensureActive()
        if (!current() || number != boundaryPage) return
        end = rows.size == existing.size
        content = replace(rows)
        number = lastPage
    }

    fun requestNext(tasks: Tasks, onLoaded: () -> Unit = {}) {
        if (number == 0 || end || needsRefill || tasks.busy || tasks.error != 0) return
        tasks.launchRead {
            // The queue can advance this shelf before Tasks replays a failed append.
            if (!end && !needsRefill) {
                load(number + 1)
                onLoaded()
            }
        }
    }

    fun searchMore(tasks: Tasks, filter: PlaylistFilter, translations: TranslationQuery? = null) {
        if (number == 0 || end || needsRefill || tasks.busy || tasks.error != 0) return
        tasks.launchRead(pageRead(number + 1, filter, translations))
    }

    // Only video feeds fill short pages. Playlist shelves batch the whole directory inside load().
    fun pageRead(first: Int, filter: PlaylistFilter?, translations: TranslationQuery? = null): suspend () -> Unit {
        // Tasks reuses this block on retry, including after a partial refresh.
        var next = first
        return read@{
            if (next > 1 && next <= number) {
                // Count pages supplied by the queue against the original fill limit.
                next = number + 1
                if (end || next >= first + 3) return@read
            }
            do {
                load(next)
                next = number + 1 // A completed in-flight read can restore an entire range.
                if (filter == null || end || next >= first + 3) break
                val videos = content.videos
                val enough = if (videos.size < 128) filter.hasEnoughMatches(videos, translations = translations)
                    else withContext(Dispatchers.Default) { filter.hasEnoughMatches(videos, translations = translations) }
            } while (!enough)
        }
    }

    // An author page can contain only other artists. Permit gaps without repeatedly
    // following a site that serves the same filtered page forever.
    private var emptyArtistPages = 0

    suspend fun load(n: Int) {
        require(n == 1 || !needsRefill && n == number + 1)
        appending = n > 1
        if (n == 1 && cacheKey != null) {
            val first = if (number == 0) cache.initialRead(cacheKey) else cache.begin(cacheKey)
            entry = first
            if (first.loadedAt != null) {
                content = first.content
                number = first.number
                end = first.end
                clearRemovals()
                if (playlistSite != null && !end) revalidate()
                return
            }
        }
        if (playlistSite != null) {
            require(n == 1)
            // Publish only a complete directory, so a failed refresh leaves the old rows intact.
            val items = linkedMapOf<String, CollectionItem>()
            var last = 0
            var stalled = 0
            while (playlistSite == Site.R34 || last < 50) {
                val batch = fetch(++last).items
                currentCoroutineContext().ensureActive()
                if (batch.isEmpty()) break
                val before = items.size
                for (item in batch) {
                    if (playlistSite == Site.HANIME) items.putIfAbsent(item.id, item)
                    else items[item.id] = item
                }
                if (items.size > before) stalled = 0
                else if (playlistSite == Site.HANIME) break
                else if (++stalled >= 3) throw java.io.IOException("Playlist pagination stalled")
            }
            content = Page(items = items.values.toList())
            number = last
            end = true
            publish(refresh = true)
            return
        }
        val batch = fetch(n)
        currentCoroutineContext().ensureActive()
        if (n == 1) clearRemovals()
        val previous = if (n == 1) Page() else content
        val visible = if (removedVideos.isEmpty()) batch
            else batch.copy(videos = batch.videos.filterNot { it.id in removedVideos })
        val merged = previous.append(visible)
        if (n == 1 || !batch.filteredOut) emptyArtistPages = 0
        if (batch.filteredOut) emptyArtistPages++
        end = batch.end || merged == previous && (!batch.filteredOut || emptyArtistPages >= 5)
        content = merged
        number = n
        publish(refresh = n == 1)
    }
}

@Composable
internal fun rememberShelfPages(tasks: Tasks, initialFilter: PlaylistFilter? = null,
                               playlistSite: Site? = null, cacheKey: ShelfKey? = null,
                               active: Boolean = true, queue: PlaylistQueue? = null,
                               translations: TranslationQuery? = null,
                               fetch: suspend (Int) -> Page): ShelfPages {
    val latestFetch by rememberUpdatedState(fetch)
    val pages = remember(playlistSite, cacheKey, queue) {
        ShelfPages(playlistSite, cacheKey) { latestFetch(it) }.also { pages ->
            queue?.session?.shelf?.let(pages::restoreQueue)
        }
    }
    if (queue != null) DisposableEffect(pages) {
        onDispose { queue.session?.shelf = pages.queueShelf() }
    }
    // Revalidate the entire retained range when the queue closes, not during playback.
    val read = active && queue?.session == null
    LaunchedEffect(pages, read) {
        if (read && pages.needsRead()) {
            if (pages.number > 0) tasks.launchRead { pages.revalidate() }
            else tasks.launchRead(pages.pageRead(1, initialFilter, translations))
        }
    }
    return pages
}
