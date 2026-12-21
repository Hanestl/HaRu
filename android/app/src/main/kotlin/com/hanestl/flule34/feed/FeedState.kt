package com.hanestl.flule34.feed

import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.account.FollowingUpdates
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.loadIssue
import kotlinx.coroutines.*

// Only the two top-level destinations share their actual timelines with idle loading.
internal val LocalHomeFeeds = staticCompositionLocalOf<Map<Site, FeedState>> { emptyMap() }

internal class Timeline(
    private val listing: Listing? = null,
    private val disk: PageSnapshotStore? = PageSnapshots.store,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val grid = LazyStaggeredGridState()
    var videos by mutableStateOf<List<Video>>(emptyList())
    var next by mutableIntStateOf(1)
    var more by mutableStateOf(true)
    var busy by mutableStateOf(false)
    var failed by mutableIntStateOf(0)
    var retry by mutableIntStateOf(0)
    var pending by mutableStateOf(false)
    var refresh by mutableStateOf(false)
    private var queuedRefresh = false
    private var scrollToStart = false
    var needsPrefetchFill by mutableStateOf(false)
        private set
    var issue by mutableStateOf(LoadIssue.GENERIC)

    val canPrefetchFirstPage get() = next == 1 && !busy && !pending && !refresh

    val reverseSearch = ReverseSearchPages()
    private val seenRawIds = hashSetOf<String>()
    private val slot = listing?.let { disk?.homeKey(it) }
    private val created = disk?.generation ?: 0L
    private var loadedAt: Long? = null
    private var restoredHead = false

    init {
        disk?.lookup(slot, LISTING_LIFETIME)?.let { saved ->
            acceptIdlePage(saved.content.videos)
            loadedAt = saved.saved
            restoredHead = true
        }
    }

    // Do not disturb a scrolled page. Revalidate at the top on the next visit.
    fun expiredAtTop() = loadedAt?.let { clock() - it !in 0L until LISTING_LIFETIME } == true &&
        !grid.canScrollBackward && !pending && !busy

    // A stale disk head is a visual placeholder only. It must not seed the pagination
    // cursor, satisfy an idle request, or supply metadata to the real page.
    fun expiredPreview(): PageHead? {
        if (next != 1 || listing == null || slot == null) return null
        return disk?.expiredHome(listing, slot, created)
    }

    fun ownsCurrentSlot() = listing == null || disk == null ||
        (created == disk.generation && slot == disk.homeKey(listing))

    fun saveIdle() {
        if (next == 2) disk?.save(slot, PageHead(content =
            com.hanestl.flule34.account.Page(videos = videos), end = !more), created)
    }

    private fun acceptPage(number: Int, page: FeedPage) {
        val first = number == 1
        val merged = mergePage(videos, page.videos, first)
        if (first) {
            seenRawIds.clear()
            restoredHead = false
            loadedAt = clock()
        }
        // A page can advance through the source even if every new row was filtered out.
        more = !page.end && (page.rawIds?.let { seenRawIds.addAll(it) }
            ?: (page.videos.isNotEmpty() && (first || merged.size > videos.size)))
        videos = merged
        next = number + 1
    }

    fun acceptIdlePage(first: List<Video>) = acceptIdlePage(FeedPage(first))

    fun acceptIdlePage(first: FeedPage) {
        if (!canPrefetchFirstPage || failed != 0 || first.directFailure != null) return
        acceptPage(1, first)
        needsPrefetchFill = more && videos.size < 8
    }

    fun acceptPrefetch(firstPage: List<Video>) {
        // Foreground requests may have advanced the page while prefetch was in flight.
        if (!canPrefetchFirstPage || firstPage.isEmpty()) return
        acceptPage(1, FeedPage(firstPage))
        needsPrefetchFill = videos.size < 8
        failed = 0
        issue = LoadIssue.GENERIC
    }

    fun retryAfterVerification(): () -> Unit {
        val page = failed
        val attempt = retry
        return {
            if (page != 0 && failed == page && retry == attempt && listing?.isCurrent != false && ownsCurrentSlot()) {
                request(false)
            }
        }
    }

    fun request(reset: Boolean) {
        if (busy) {
            // Do not change the effect key: the in-flight page must finish first.
            if (reset) {
                queuedRefresh = true
                refresh = true
                scrollToStart = true
            }
            return
        }
        if (pending && (refresh || !reset)) return
        scrollToStart = reset
        refresh = reset || failed == 1
        pending = true
        failed = 0
        retry++
    }

    suspend fun load(page: Int, fetch: suspend (Int) -> List<Video>) =
        loadPage(page) { FeedPage(fetch(it)) }

    suspend fun loadPage(page: Int, fetch: suspend (Int) -> FeedPage) = loadPage(page, true, fetch)

    suspend fun loadPage(page: Int, fill: Boolean, fetch: suspend (Int) -> FeedPage) {
        if (busy) return
        // A fresh restore may have expired while the screen was away. Re-enter the
        // same bounded preview path, but never discard a paged or scrolled range.
        if (page == 1 && restoredHead && next == 2 && expiredAtTop()) {
            restoredHead = false
            loadedAt = null
            videos = emptyList()
            next = 1
        }
        busy = true
        pending = false
        var requested = page
        var attempts = if (needsPrefetchFill && page == 2) 1 else 0
        needsPrefetchFill = false
        try {
            do {
                queuedRefresh = false
                failed = 0
                try {
                    do {
                        val result = fetch(requested)
                        currentCoroutineContext().ensureActive()
                        if (listing?.isCurrent == false || !ownsCurrentSlot()) return
                        result.directFailure?.let { failure ->
                            if (videos.isEmpty()) videos = result.videos
                            throw failure // Do not advance the cursor or replace a prior successful range.
                        }
                        acceptPage(requested, result)
                        if (requested == 1) saveIdle()
                        if (requested == 1 && scrollToStart && grid.canScrollBackward) grid.scrollToItem(0)
                        requested = next
                        attempts++
                    } while (fill && !queuedRefresh && more && attempts < 3 && videos.size < 8)
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (!queuedRefresh) {
                        failed = requested
                        issue = error.loadIssue()
                    }
                }
                requested = 1
                attempts = 0
            } while (queuedRefresh)
        } finally {
            queuedRefresh = false
            scrollToStart = false
            busy = false
            refresh = false
        }
    }
}

internal data class Listing(
    val site: Site, val channel: Channel?, val query: String, val filters: Filters, val path: String,
    // Capture at request creation so remember(), idle throttling and cache lookups share one generation.
    private val followingToken: Any? = if (channel?.following == true) FollowingUpdates.token(site) else null,
) {
    val isCurrent get() = followingToken == null || followingToken === FollowingUpdates.token(site)

    // Localized channel labels are display-only, not part of the page identity.
    fun cacheKey() = if (channel == null) this else copy(channel = channel.copy(title = ""))

    fun params() = when {
        path.isNotEmpty() -> filters.params() + ("path" to path)
        channel != null -> channel.params(filters)
        else -> filters.params()
    }
}

internal val channelSortOptions = mapOf(
    "post_date" to R.string.feed_latest, "video_viewed" to R.string.feed_views,
    "rating" to R.string.feed_highest_rated, "duration" to R.string.feed_long, "pseudo_rand" to R.string.feed_random,
)

internal class HomeChannels {
    var index by mutableIntStateOf(1)
    // A rapid A -> B -> A must not inherit the timer of the first selection.
    var pendingSelection by mutableStateOf<Any?>(null)
        private set
    val channelPending get() = pendingSelection != null

    fun selectChannel(site: Site, next: Int) {
        if (index == next) return
        pendingSelection = if (site == Site.HANIME) Any() else null
        index = next
    }

    suspend fun settleChannel() {
        val selected = pendingSelection ?: return
        delay(300)
        if (pendingSelection === selected) pendingSelection = null
    }

    val channelScroll = androidx.compose.foundation.lazy.LazyListState()
}

internal class HomeNavigation : ViewModel() {
    val channels = HomeChannels()

    // Retain just the current pair of owners: searches can switch sites within either home.
    private var owners: Map<Site, String>? = null
    private var state: FeedState? = null

    fun current(sessions: Map<Site, String>): FeedState {
        if (sessions != owners) {
            owners = sessions
            state = FeedState(channels)
        }
        return checkNotNull(state)
    }
}

internal class FeedState(
    private val home: HomeChannels = HomeChannels(), private val disk: PageSnapshotStore? = PageSnapshots.store,
) : ViewModel() {
    var index: Int
        get() = home.index
        set(value) { home.index = value }
    val channelScroll get() = home.channelScroll
    val pendingSelection get() = home.pendingSelection
    val channelPending get() = home.channelPending
    fun selectChannel(site: Site, next: Int) = home.selectChannel(site, next)
    suspend fun settleChannel() = home.settleChannel()

    // Keep filter drafts with this owner, not in the navigation shared across sign-ins.
    private var channelFilters by mutableStateOf(emptyMap<Int, Filters>())
    private var defaultFilters by mutableStateOf(Filters())
    fun filtersFor(page: Int) = channelFilters[page] ?: defaultFilters
    fun updateFilters(page: Int, value: Filters) { channelFilters = channelFilters + (page to value) }
    var filters: Filters
        get() = filtersFor(index)
        set(value) = updateFilters(index, value)
    private var lastDefaultOrientation: ContentOrientation? = null

    fun syncHomeOrientation(orientation: ContentOrientation) {
        // A manual choice on the home page survives unrelated preference updates.
        if (lastDefaultOrientation == orientation) return
        lastDefaultOrientation = orientation
        defaultFilters = Filters().set("flag1", orientation.flag)
        channelFilters = channelFilters.mapValues { (_, filters) -> filters.set("flag1", orientation.flag) }
    }

    var searchFilters by mutableStateOf(Filters())
    var search by mutableStateOf(false)
    var searchSite by mutableStateOf<Site?>(null)
        private set
    var typing by mutableStateOf(false)
    var input by mutableStateOf("")
    var query by mutableStateOf("")
    var scope by mutableStateOf("")
    var discovery by mutableStateOf(false)
    private var returnToDirectory = false
    var directory by mutableStateOf("tag")
    var directoryText by mutableStateOf("")

    fun selectDirectory(kind: String) {
        if (kind == directory) return
        // A local channel filter must never become a remote suggestion query.
        directoryText = ""
        directory = kind
    }

    var searchResults by mutableStateOf(SearchResults())
        private set
    // Search submissions have their own lifetime, independent of cached home and collection pages.
    var searchTimeline by mutableStateOf(Timeline())
        private set
    var ranking by mutableStateOf<RankingRoute?>(null)
    var artistText by mutableStateOf("")
    val directoryCache = DirectoryCache(disk)
    val artistCache = DirectoryCache(disk)
    val hanDirectoryScroll = androidx.compose.foundation.lazy.LazyListState()
    var collection by mutableStateOf<DiscoveryItem?>(null)
    var collectionFilters by mutableStateOf(Filters())
    var verificationRevision by mutableIntStateOf(0)
    var initialized = false
    var seeds by mutableStateOf<Map<String, List<Video>>>(emptyMap())
    val generations = disk?.generations
    private var generation = disk?.generation
    private val cache = LinkedHashMap<Listing, Timeline>(16, .75f, true)
    private fun checkClear() {
        if (generation == disk?.generation) return
        generation = disk?.generation
        cache.clear()
        seeds = emptyMap()
    }
    fun timeline(listing: Listing): Timeline {
        checkClear()
        if (listing.channel?.following == true) cache.keys.removeAll { !it.isCurrent }
        val key = listing.cacheKey()
        val entry = cache[key]?.takeIf { it.ownsCurrentSlot() } ?: Timeline(listing, disk).also { cache[key] = it }
        if (cache.size > 16) cache.remove(cache.keys.first())
        return entry
    }
    fun canPrefetch(listing: Listing): Boolean {
        checkClear()
        if (!listing.isCurrent) return false
        cache[listing.cacheKey()]?.let { return it.canPrefetchFirstPage }
        return disk == null || disk.lookup(disk.homeKey(listing), LISTING_LIFETIME) == null
    }
    fun canPreload(listing: Listing) = canPrefetch(listing) && (cache[listing.cacheKey()]?.failed ?: 0) == 0
    fun acceptPreload(listing: Listing, page: FeedPage) {
        if (canPreload(listing)) timeline(listing).apply {
            acceptIdlePage(page)
            if (page.directFailure == null) saveIdle()
        }
    }
    fun homeListing(site: Site, channel: Channel, page: Int) =
        Listing(site, channel, "", if (channel.following) Filters() else filtersFor(page), "")
    private var collectionDefaultSort = "post_date"
    val hasCollectionConditions get() = collection?.let { item ->
        item.kind in setOf("tag", "category", "model") && item.id.isNotBlank() &&
            item.path !in setOf("/most-popular/", "/top-rated/")
    } == true

    fun clearCollectionConditions() {
        collectionFilters = Filters().set("sort_by", collectionDefaultSort)
    }

    fun collectionListing(site: Site): Listing {
        val item = requireNotNull(collection)
        val filters = if (hasCollectionConditions && collectionFilters.count == 0) {
            Filters().set("sort_by", "post_date")
        } else collectionFilters
        return Listing(site, null, "", filters, if (hasCollectionConditions) "" else item.path)
    }

    fun open(item: DiscoveryItem, initialFilters: Filters = Filters()) {
        if (search && typing && hasResults) dismissSearchDraft()
        collection = item
        collectionDefaultSort = initialFilters.fields["sort_by"]?.takeIf { it in channelSortOptions } ?: "post_date"
        collectionFilters = when {
            item.kind == "channel" -> Filters().set("sort_by", collectionDefaultSort)
            hasCollectionConditions -> initialFilters.set("sort_by", collectionDefaultSort)
                .toggle(Entity(item.kind, item.id, item.title))
            else -> initialFilters
        }
    }
    val hasResults get() = query.isNotBlank() || searchFilters.count > 0

    private fun dismissSearchDraft() {
        typing = false
        input = query
    }

    // A title suggestion opens a separate destination without submitting the draft.
    fun restoreSearchOnEntry() {
        if (search && collection == null && !typing && hasResults) dismissSearchDraft()
    }

    fun openLocalTag(item: DiscoveryItem) {
        // Local lookup already stopped typing before resolving the tag.
        if (hasResults) dismissSearchDraft()
        open(item)
    }

    fun openDirectorySearch(key: String, value: String) {
        returnToDirectory = discovery
        discovery = false
        search = true
        input = ""
        query = ""
        scope = ""
        applySearchFilters(Filters().set(key, value))
    }

    fun commitSearch(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && searchFilters.count == 0) return false
        startSearch(trimmed, searchFilters)
        return true
    }

    private fun startSearch(trimmed: String, chosen: Filters) {
        searchResults = SearchResults()
        input = trimmed
        query = trimmed
        scope = ""
        applySearchFilters(chosen)
    }

    // Confirming the sheet submits an edited draft. Removing a chip only updates the current results.
    fun confirmSearchFilters(chosen: Filters): String? {
        val draft = input.trim()
        if (draft == query) {
            input = draft
            applySearchFilters(chosen)
            return null
        }
        startSearch(draft, chosen)
        return draft.takeIf { it.isNotEmpty() }
    }

    fun applySearchFilters(chosen: Filters) {
        searchFilters = chosen
        searchTimeline = Timeline()
        // Removing a chip changes the committed results, not the draft above them.
        typing = !hasResults || (typing && input != query)
        if (!hasResults) scope = ""
        else if (scope in searchResults.groups) scope = "video"
    }

    fun changeSearchSite(target: Site) {
        searchSite = target
        searchResults = SearchResults()
        searchTimeline = Timeline()
        searchFilters = Filters()
        scope = ""
        if (query.isBlank()) typing = true
    }
    fun back() {
        when {
            collection != null -> collection = null
            ranking == RankingRoute.Artists -> {
                artistText = ""
                ranking = RankingRoute.Menu
            }
            ranking == RankingRoute.Menu -> ranking = null
            discovery -> {
                directoryText = ""
                discovery = false
            }
            typing && hasResults -> dismissSearchDraft()
            else -> {
                discovery = returnToDirectory
                returnToDirectory = false
                search = false
                searchSite = null
                typing = false
                searchResults = SearchResults()
                searchTimeline = Timeline()
                input = ""
                query = ""
                searchFilters = Filters()
                scope = ""
            }
        }
    }
}
