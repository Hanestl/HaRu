package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.VerificationRequired
import com.hanestl.flule34.translate.normalize
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withPermit

internal fun IOException.blocksSearch() = this is VerificationRequired || this is SSLException ||
    this is HttpFailure && status in setOf(401, 403, 429, 503)

private val options by lazy {
    HanimeOptions.genre.drop(1).map { "genre" to it } + HanimeOptions.tags.map { "tags[]" to it }
}

private fun FeedOption.exact(text: String) = listOf(value, zh, en, ja, ko).any { it.equals(text, true) }

internal fun hanimeMatches(text: String) = options.filter { it.second.matches(text) }
    .sortedByDescending { it.second.exact(text) }

internal fun hanimeFilter(kind: String, original: String): Pair<String, FeedOption>? {
    val key = if (kind == "category") "genre" else "tags[]"
    return options.firstOrNull { (field, option) -> field == key && option.exact(original) }
}

internal fun Filters.withHanimeOption(key: String, value: String) = when {
    value in values(key) -> this
    key == "genre" -> set(key, value)
    else -> toggle(key, value)
}

internal data class SearchSource(val query: String, val params: Map<String, String>)

// The entered query remains the only history entry. Filter alternatives are independent
// requests, never a mutation of the visible chips or an implicit OR across user filters.
internal fun Listing.aliasSources(aliases: List<String>): List<SearchSource> {
    val params = params()
    val results = linkedSetOf<SearchSource>()
    fun option(key: String, value: String) {
        if (key == "genre" && !params[key].isNullOrBlank() && params[key] != value) return
        results += SearchSource("", filters.withHanimeOption(key, value).params())
    }
    if (site == Site.HANIME) {
        for ((key, opt) in options) if (opt.exact(query)) option(key, opt.value)
    }
    for (text in aliases.map { it.trim() }.distinctBy(::normalize)) {
        if (text.isBlank() || normalize(text) == normalize(query)) continue
        val wire = if (site == Site.HANIME) options.firstOrNull { it.second.exact(text) } else null
        if (wire == null) results += SearchSource(text, params) else option(wire.first, wire.second.value)
    }
    return results.take(2)
}

internal suspend fun Listing.resolveAlias(
    source: SearchSource, resolve: suspend (String) -> DiscoveryItem?,
): SearchSource {
    if (site != Site.R34 || source.query.isBlank()) return source
    val item = try {
        resolve(source.query)
    } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        if (error.blocksSearch()) throw error
        null
    } ?: return source
    if (item.kind !in setOf("tag", "category") || (item.id.toLongOrNull() ?: 0L) <= 0L ||
        normalize(item.title) != normalize(source.query)) return source
    val existing = filters.entities.find { it.kind == item.kind && it.id == item.id }
    if (existing != null) return if (existing.excluded) source else SearchSource("", params())
    val added = filters.toggle(Entity(item.kind, item.id, item.title))
    return if (added == filters) source else SearchSource("", added.params())
}

// Owned by one committed Timeline. Title lookups only enrich page one. Each keyword or
// tag source can continue even when the other sources are empty, filtered or repeating.
internal class ReverseSearchPages {
    private class Branch(val source: SearchSource, val index: Int, val seen: MutableSet<String> = hashSetOf())
    private var remaining = listOf<Branch>()

    suspend fun load(
        listing: Listing, number: Int, aliases: List<SearchSource>,
        direct: suspend () -> FeedPage,
        resolve: suspend (String) -> DiscoveryItem?,
        fetch: suspend (Site, String, Int, Map<String, String>) -> FeedPage,
    ): FeedPage {
        val branches = if (number == 1) (listOf(SearchSource(listing.query, listing.params())) + aliases)
            .mapIndexed { i, source -> Branch(source, i) } else remaining
        val rows = linkedMapOf<String, Video>()
        val progress = hashSetOf<String>()
        val advances = mutableListOf<Pair<Branch, Set<String>>>()
        val fetched = mutableSetOf<SearchSource>()
        var failedAlias: IOException? = null
        for (branch in branches) {
            currentCoroutineContext().ensureActive()
            val source = if (number == 1 && branch.index != 0) {
                listing.resolveAlias(branch.source, resolve)
            } else branch.source
            currentCoroutineContext().ensureActive()
            if (!fetched.add(source)) continue
            val response = try {
                if (branch.index == 0) direct() else reverseSearchSlots.withPermit {
                    fetch(listing.site, source.query, number, source.params)
                }
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                if (branch.index == 0 || error.blocksSearch()) throw error
                if (failedAlias == null) failedAlias = error
                continue
            }
            currentCoroutineContext().ensureActive()
            if (response.directFailure != null) return response
            for (video in response.videos) if (video.site == listing.site) rows.putIfAbsent(video.identity(), video)
            val ids = response.rawIds ?: response.videos.mapTo(hashSetOf()) { it.identity() }
            if (!response.end && ids.any { it !in branch.seen }) {
                advances += (if (source == branch.source) branch else Branch(source, branch.index)) to ids
                for (id in ids) progress += "${branch.index}:$id"
            }
        }
        currentCoroutineContext().ensureActive()
        if (rows.isEmpty()) failedAlias?.let { throw it }
        remaining = advances.map { (branch, ids) -> branch.apply { seen.addAll(ids) } }
        return FeedPage(rows.values.toList(), progress, end = remaining.isEmpty())
    }
}
