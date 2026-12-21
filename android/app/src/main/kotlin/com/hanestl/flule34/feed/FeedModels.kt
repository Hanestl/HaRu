package com.hanestl.flule34.feed

import com.hanestl.flule34.*
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.UnrecognizedFeed
import com.hanestl.flule34.network.VerificationRequired
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

internal data class Entity(val kind: String, val id: String, val name: String, val excluded: Boolean = false)

internal enum class ContentOrientation(val key: String, val flag: String) {
    ALL("all", ""), STRAIGHT("straight", "2109"), GAY("gay", "192"),
    FUTA("futa", "15"), MUSIC("music", "4747"), IWARA("iwara", "1821");

    companion object {
        fun from(saved: String?) = entries.firstOrNull { it.key == saved || it.flag == saved } ?: ALL
    }
}

internal data class DetailSearch(val query: String, val filters: Filters = Filters())

// Preserve the site's source parameters together in the existing URI-encoded query route.
internal fun Detail.searchMetadata(kind: String, name: String, navigate: (String, String) -> Unit) {
    val tag = if (video.site == Site.HANIME && kind == "tag") hanimeTags[name] else null
    val artist = if (video.site == Site.HANIME && kind == "model") {
        hanimeArtistSearches[name] ?: HanimeArtistSearch(name, "")
    } else null
    when {
        tag != null -> navigate("hanime-tag", JSONArray(listOf(tag.value, tag.genre)).toString())
        artist != null -> navigate("hanime-artist", JSONArray(listOf(artist.query, artist.genre, artist.sort)).toString())
        else -> navigate(kind, name)
    }
}

internal fun detailSearch(site: Site, kind: String, name: String): DetailSearch {
    val value = name.trim()
    if (site != Site.HANIME) return DetailSearch(value)
    return when (kind) {
        "hanime-tag" -> {
            val tag = JSONArray(value)
            DetailSearch("", Filters().set("tags[]", tag.getString(0)).set("genre", tag.getString(1)))
        }
        "hanime-artist" -> {
            val artist = JSONArray(value)
            DetailSearch(artist.getString(0), Filters().set("genre", artist.getString(1)).set("sort", artist.optString(2)))
        }
        "category" -> DetailSearch("", Filters().set("genre", value))
        "model" -> DetailSearch("", Filters().set("brands[]", value))
        else -> DetailSearch(value)
    }
}

internal data class Filters(
    val fields: Map<String, String> = emptyMap(),
    val entities: List<Entity> = emptyList()
) {
    fun set(key: String, value: String) = copy(fields = if (value.isBlank()) fields - key else fields + (key to value))
    fun values(key: String) = fields[key]?.split("|").orEmpty()
    fun toggle(key: String, value: String): Filters {
        val current = values(key)
        return set(key, (if (value in current) current - value else current + value).joinToString("|"))
    }

    fun toggle(item: Entity): Filters {
        val prior = entities.firstOrNull { it.kind == item.kind && it.id == item.id }
        val rest = entities.filterNot { it == prior }
        if (prior?.excluded == item.excluded) return copy(entities = rest)
        if (rest.count { it.kind == item.kind && it.excluded == item.excluded } >= 5) return this
        return copy(entities = rest + item)
    }

    val count: Int get() {
        val pairedDate = "post_date_from" in fields && "post_date_to" in fields
        val pairedDuration = "duration_from" in fields && "duration_to" in fields
        return fields.keys.sumOf { values(it).size } + entities.size -
            (if (pairedDate) 1 else 0) - (if (pairedDuration) 1 else 0)
    }
    val valid: Boolean get() {
        val from = fields["duration_from"]?.toIntOrNull() ?: 0
        val to = fields["duration_to"]?.toIntOrNull() ?: Int.MAX_VALUE
        val start = fields["post_date_from"].orEmpty()
        val end = fields["post_date_to"].orEmpty()
        return from in 0..to && (end.isBlank() || start <= end)
    }

    fun params() = fields.toMutableMap().apply {
        val included = entities.filterNot { it.excluded }
        included.groupBy { it.kind }.forEach { (kind, items) ->
            put("${kind}_ids", items.joinToString(",", prefix = "all,") { it.id })
        }
        val excluded = entities.filter { it.excluded }
        if (excluded.isNotEmpty()) put("temp_skip_items", excluded.joinToString(",") {
            val type = if (it.kind == "category") "cat" else it.kind
            "$type:${it.id}"
        })
    }
}

internal fun daysAgo(days: Int, now: Calendar = Calendar.getInstance()): String {
    val date = now.clone() as Calendar
    date.add(Calendar.DATE, -days)
    return SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = date.timeZone }.format(date.time)
}

internal data class Channel(val field: String, val value: String, val title: String) {
    val following get() = field == "following"
    fun params(filters: Filters) = mapOf(field to value) + filters.params()
}

internal fun adjacentChannels(channels: List<Channel>, index: Int): List<Channel> {
    if (channels.size < 2 || index !in channels.indices) return emptyList()
    val previous = if (index == 0) channels.lastIndex else index - 1
    val next = if (index == channels.lastIndex) 0 else index + 1
    return listOf(channels[previous], channels[next]).distinct().filterNot { it.following }
}

internal fun hanimeChannels(language: String, following: String) = buildList {
    add(Channel("following", "1", following))
    fun addOptions(field: String, options: List<FeedOption>) = options.forEach {
        add(Channel(field, it.value, it.label(language)))
    }
    addOptions("sort", HanimeOptions.sort.take(2))
    addOptions("genre", HanimeOptions.genre.drop(1))
    addOptions("sort", listOf(HanimeOptions.sort[7]))
}

internal fun normalizeSection(title: String) = title.replace("更多", "")
    .replace("arrow_forward_ios", "").replace("2.5D動畫", "2.5D").trim()

internal fun Video.identity() = id.ifBlank { url }

internal suspend fun Listing.loadFeedPage(
    page: Int, titles: suspend (String) -> List<Video>,
    fetch: suspend (Site, String, Int, Map<String, String>) -> List<Video>,
): List<Video> = loadFeedResult(page, titles) { site, text, number, params ->
    FeedPage(fetch(site, text, number, params))
}.videos

internal val reverseSearchSlots = Semaphore(2)

internal suspend fun Listing.loadFeedResult(
    page: Int, titles: suspend (String) -> List<Video>,
    pages: ReverseSearchPages? = null,
    aliases: suspend (String) -> List<String> = { emptyList() },
    resolve: suspend (String) -> com.hanestl.flule34.network.DiscoveryItem? = { null },
    onDirect: (List<Video>) -> Unit = {},
    fetch: suspend (Site, String, Int, Map<String, String>) -> FeedPage,
): FeedPage {
    val params = params()
    if (channel != null || path.isNotBlank() || query.isBlank()) return fetch(site, query, page, params)
    if (page != 1) {
        val direct = suspend { fetch(site, query, page, params) }
        return pages?.load(this, page, emptyList(), direct, resolve, fetch) ?: direct()
    }

    // Publish a preview before waiting for the catalog or reverse searches. Only the final
    // merged page owns pagination and retry state. Never issue the direct request twice.
    val direct = try {
        Result.success(fetch(site, query, page, params))
    } catch (error: java.io.IOException) {
        currentCoroutineContext().ensureActive()
        if (error is HttpFailure || error is UnrecognizedFeed || error.blocksSearch()) throw error
        Result.failure(error)
    }
    currentCoroutineContext().ensureActive()
    val preview = direct.getOrNull()?.videos.orEmpty().filter { it.site == site }.distinctBy { it.identity() }
    if (preview.isNotEmpty()) onDirect(preview)
    currentCoroutineContext().ensureActive()
    val matches = titles(query).asSequence().filter { it.site == site && it.id.isNotBlank() }
        .distinctBy { it.id }.take(6).toList()
    currentCoroutineContext().ensureActive()
    if (matches.isEmpty()) direct.getOrThrow()
    if (pages == null) return titlePage(direct, matches, fetch)
    val alternatives = aliasSources(aliases(query))
    return pages.load(this, page, alternatives, {
        titlePage(direct, matches.take(6 - alternatives.size), fetch)
    }, resolve, fetch)
}

private suspend fun Listing.titlePage(
    direct: Result<FeedPage>, matches: List<Video>,
    fetch: suspend (Site, String, Int, Map<String, String>) -> FeedPage,
): FeedPage {
    if (matches.isEmpty()) return direct.getOrThrow()
    val params = params()
    suspend fun search(text: String, optional: Boolean): Result<FeedPage> = try {
        currentCoroutineContext().ensureActive()
        Result.success(fetch(site, text, 1, params))
    } catch (e: java.io.IOException) {
        currentCoroutineContext().ensureActive()
        if (e is HttpFailure && e.status == 429) throw e
        if (!optional && (e is VerificationRequired || e is javax.net.ssl.SSLException)) throw e
        Result.failure(e)
    }

    // IDs are only unique inside one site. Match the first, same-site preview even if a
    // different source returned a duplicate ID later in the response.
    val byId = linkedMapOf<String, Video>()
    for (video in direct.getOrNull()?.videos.orEmpty()) {
        if (video.site == site) byId.putIfAbsent(video.identity(), video)
    }
    // Several translated records can have the same original title. Query each title once.
    val originals = matches.map { it.title }.distinct().filter { it.isNotBlank() && it != query }
    val reverse = coroutineScope {
        originals.associateWith { text ->
            async { reverseSearchSlots.withPermit { search(text, optional = byId.isNotEmpty()) } }
        }.mapValues { it.value.await() }
    }
    val merged = buildList {
        for (match in matches) {
            val found = reverse[match.title]?.getOrNull()?.videos?.firstOrNull { it.site == site && it.id == match.id }
            val existing = byId.remove(match.id)
            val result = found ?: existing ?: match.takeIf { filters.count == 0 }
            if (result != null) add(result)
        }
        addAll(byId.values)
    }
    // With active filters an offline title alone cannot establish a match or a definitive empty result.
    if (merged.isEmpty()) {
        direct.getOrThrow()
        reverse.values.forEach { it.getOrThrow() }
    }
    // An empty direct page ends pagination even if reverse lookups supplied visible rows.
    val rawIds = direct.getOrNull()?.let { if (it.videos.isEmpty()) it.rawIds.orEmpty() else it.rawIds }
    return FeedPage(merged, rawIds, direct.exceptionOrNull() as? java.io.IOException,
        end = direct.getOrNull()?.end == true)
}

// A seed is a placeholder for page one, never an additional page.
internal fun mergePage(existing: List<Video>, incoming: List<Video>, reset: Boolean): List<Video> {
    if (!reset) return (existing + incoming).distinctBy { it.identity() }
    val byId = existing.associateBy { it.identity() }
    return incoming.distinctBy { it.identity() }.map { video ->
        val seed = byId[video.identity()] ?: return@map video
        video.copy(
            thumbnail = video.thumbnail.ifBlank { seed.thumbnail },
            author = video.author.ifBlank { seed.author },
            views = video.views.ifBlank { seed.views },
            duration = video.duration.ifBlank { seed.duration },
            preview = video.preview.ifBlank { seed.preview }
        )
    }
}

internal fun shouldSaveHistory(user: String?, save: Boolean, query: String) =
    !user.isNullOrBlank() && save && query.isNotBlank()

internal fun previewQueries(video: Video) = listOf(
    video.title.trim(),
    video.url.substringBefore('?').trimEnd('/').substringAfterLast('/').replace('-', ' ').trim()
).filter { it.isNotBlank() && it != video.id }.distinct()
