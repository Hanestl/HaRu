package com.hanestl.flule34.translate

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.matchesDetail
import com.hanestl.flule34.network.resolvePage
import com.hanestl.flule34.network.watchUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

// A partition is updated incrementally when a translation is edited or removed.
internal data class SearchGroup(val site: String, val language: String, val kind: String)
internal fun Term.searchGroup() = SearchGroup(site, target, kind)
internal typealias SearchRows = Map<SearchGroup, Map<String, SearchRow>>

// Computed only for a new or changed row, not for every keystroke or list item.
internal class SearchRow(val entry: Entry) {
    val aliases = buildList<SearchAlias> {
        fun addAlias(value: String?, source: Int, layer: Layer?) {
            if (value != null) add(SearchAlias(value, normalize(value), source, layer))
        }
        addAlias(entry.user?.value, 0, entry.user)
        addAlias(entry.builtIn, 1, null)
        addAlias(entry.learned?.value, 2, entry.learned)
    }
}

internal class SearchAlias(val value: String, val text: String, val source: Int, val layer: Layer?)

private class Hit(val entry: Entry, val alias: SearchAlias, val rank: Int) {
    val original: String get() = if (entry.term.kind == "title") {
        alias.layer?.original?.trim().orEmpty().ifEmpty {
            entry.user?.original?.trim().orEmpty().ifEmpty { entry.learned?.original?.trim().orEmpty() }
        }
    } else entry.original.trim().ifEmpty { entry.term.canonical }

    fun title(site: Site): TitleSuggestion? {
        val id = entry.term.canonical
        if (!videoId.matches(id)) return null
        val url = when (site) {
            Site.HANIME -> watchUrl(site, id)
            Site.R34 -> {
                val slug = alias.layer?.slug?.trim()?.takeIf { it.isNotBlank() } ?: return null
                if (slug.any { it in "/?#" || it == '\\' || it.isISOControl() } ||
                    slug.replace("%2e", ".", true) in listOf(".", "..")) return null
                site.resolvePage("/video/$id/").newBuilder().addEncodedPathSegment(slug).addPathSegment("").build()
            }
        }
        val video = Video(site, id, original.ifEmpty { id }, url.toString())
        if (!video.matchesDetail(url)) return null
        return TitleSuggestion(video, alias.value)
    }
}

private val videoId = Regex("[1-9][0-9]*")
private val hitOrder = compareBy<Hit>({ it.rank }, { it.alias.source },
    { if (it.entry.term.kind == "title") 0 else it.alias.value.length }, { it.original }, { it.entry.term.canonical })
private val titleOrder = compareBy<Hit>({ it.rank }, { it.alias.source }, { it.entry.term.canonical })

private fun Comparator<Hit>.checking(job: Job?): Comparator<Hit> = if (job == null) this else Comparator { left, right ->
    job.ensureActive()
    compare(left, right)
}

private fun searchRows(entries: Collection<Entry>, job: Job?): SearchRows {
    val groups = mutableMapOf<SearchGroup, MutableMap<String, SearchRow>>()
    for (entry in entries) {
        job?.ensureActive()
        groups.getOrPut(entry.term.searchGroup()) { mutableMapOf() }[entry.term.canonical] = SearchRow(entry)
    }
    job?.ensureActive()
    return groups
}

// A query retains one immutable catalog revision. List filtering does a key lookup even on the UI thread.
internal class TranslationQuery internal constructor(
    val query: String, private val language: String, private val rows: SearchRows,
) {
    private val needle = normalize(query)
    private val hits = mutableMapOf<Pair<Site, String>, List<Hit>>()

    companion object {
        val Empty = TranslationQuery("", ZH, emptyMap())

        fun from(entries: Collection<Entry>, language: String, query: String, job: Job? = null) =
            if (query.isBlank()) Empty else TranslationQuery(query.trim(), language, searchRows(entries, job))
    }

    fun matches(video: Video) = matches(video.site, "title", video.title, video.id)

    fun matchesTranslation(video: Video) = matchesTranslation(video.site, "title", video.title, video.id)

    fun matches(site: Site, kind: String, original: String, slug: String = ""): Boolean =
        original.contains(query, ignoreCase = true) || matchesTranslation(site, kind, original, slug)

    fun matchesTranslation(site: Site, kind: String, original: String, slug: String = ""): Boolean {
        if (needle.isEmpty() || kind !in kinds) return false
        val key = if (kind == "title" && slug.isNotBlank()) slug else normalize(original)
        if (key.isBlank() || key.length > 1000 || '\u0000' in key) return false
        val row = rows[SearchGroup(site.id, language, kind)]?.get(key) ?: return false
        return row.aliases.any { needle in it.text }
    }

    // SQL and search suggestions need the inverse direction. Keep only matching rows, never search text on disk.
    private fun hits(site: Site, kind: String, job: Job? = null): List<Hit> {
        if (needle.isEmpty() || kind !in kinds) return emptyList()
        val key = site to kind
        synchronized(hits) { hits[key]?.let { return it } }
        val matches = mutableListOf<Hit>()
        val group = rows[SearchGroup(site.id, language, kind)] ?: return emptyList()
        for (row in group.values) {
            job?.ensureActive()
            var best: Hit? = null
            for (alias in row.aliases) {
                val rank = when {
                    alias.text == needle -> 0
                    alias.text.startsWith(needle) -> 1
                    needle in alias.text -> 2
                    else -> continue
                }
                if (best == null || rank < best.rank) best = Hit(row.entry, alias, rank)
            }
            if (best != null) matches += best
        }
        matches.sortWith((if (kind == "title") titleOrder else hitOrder).checking(job))
        job?.ensureActive()
        return synchronized(hits) { hits.getOrPut(key) { matches } }
    }

    fun titleIds(site: Site): Set<String> = hits(site, "title").mapTo(linkedSetOf()) { it.entry.term.canonical }

    private val originals = mutableMapOf<Pair<Site, String>, Set<String>>()

    fun aliases(site: Site, kind: String, job: Job? = null): Set<String> {
        if (needle.isEmpty() || kind !in kinds) return emptySet()
        val key = site to kind
        synchronized(originals) { originals[key]?.let { return it } }
        val names = hits(site, kind, job).asSequence().onEach { job?.ensureActive() }.map { it.original }
            .filter { it.isNotBlank() }.toCollection(linkedSetOf())
        return synchronized(originals) { originals.getOrPut(key) { names } }
    }

    suspend fun directoryKind(site: Site, original: String): String? = withContext(Dispatchers.Default) {
        val job = coroutineContext.job
        when (original) {
            in aliases(site, "tag", job) -> "tag"
            in aliases(site, "category", job) -> "category"
            else -> null
        }
    }

    @Composable
    fun rememberDirectoryAliases(kind: String, filter: Boolean = false): List<String>? {
        if (needle.isEmpty() || kind != "tag" && kind != "category") return emptyList()
        val result = remember(this, kind, filter) { mutableStateOf<List<String>?>(null) }
        LaunchedEffect(this, kind, filter) { result.value = directoryAliases(kind, filter) }
        return result.value
    }

    suspend fun directoryAliases(kind: String, filter: Boolean = false): List<String> {
        if (needle.isEmpty() || kind != "tag" && kind != "category") return emptyList()
        return withContext(Dispatchers.Default) {
            if (filter) filterTerms(kind, coroutineContext.job)
            else aliases(Site.R34, kind, coroutineContext.job).take(2)
        }
    }

    // A single Latin letter is usually unfinished input. Only a complete CJK
    // translation can expand a short query into a valid website search term.
    internal fun filterTerms(kind: String, job: Job? = null): List<String> {
        if (query.length < 2 && query.singleOrNull()?.let { Character.isIdeographic(it.code) } != true) return emptyList()
        return hits(Site.R34, kind, job).asSequence().onEach { job?.ensureActive() }
            .filter { query.length >= 2 || it.rank == 0 }
            .map { it.original.trim() }
            .filter { it.length >= 2 && normalize(it) != needle }
            .distinctBy(::normalize).take(2).toList()
    }

    internal fun names(site: Site, kind: String, job: Job?) = hits(site, kind, job).take(8).map {
        TagSuggestion(it.original, it.entry.effective() ?: it.alias.value, it.alias.value)
    }

    internal fun titles(site: Site, job: Job?) = hits(site, "title", job).asSequence()
        .onEach { job?.ensureActive() }.mapNotNull { it.title(site) }.take(8).toList()

    internal fun directAliases(site: Site, job: Job?): List<String> {
        val names = kinds.flatMap { hits(site, it, job) }.sortedWith(hitOrder.checking(job))
        return names.asSequence().onEach { job?.ensureActive() }.filter { hit ->
            hit.entry.term.kind != "title" || hit.title(site) == null
        }.map { it.original }.filter { it.isNotBlank() && normalize(it) != needle }
            .distinctBy(::normalize).take(8).toList()
    }
}

@Composable
internal fun rememberTranslationQuery(query: String): TranslationQuery {
    if (query.isBlank()) return TranslationQuery.Empty
    val translations = Translations.get(LocalContext.current)
    val options by translations.options.collectAsState()
    val language = options.language(LocalConfiguration.current.locales[0].language)
    val snapshot by translations.catalog.snapshots.collectAsState()
    return remember(snapshot, language, query) {
        TranslationQuery(query.trim(), language, snapshot?.searchRows.orEmpty())
    }
}

internal data class TagSuggestion(val original: String, val translation: String, val matched: String = translation)
internal data class TitleSuggestion(val video: Video, val translation: String)
internal data class LocalSuggestions(
    val tags: List<TagSuggestion> = emptyList(),
    val titles: List<TitleSuggestion> = emptyList(),
    val categories: List<TagSuggestion> = emptyList(),
) {
    val isEmpty get() = tags.isEmpty() && titles.isEmpty() && categories.isEmpty()
}

internal fun tagSuggestions(
    entries: Collection<Entry>, site: Site, lang: String, query: String, job: Job? = null,
) = TranslationQuery.from(entries, lang, query, job).names(site, "tag", job)

internal fun titleSuggestions(
    entries: Collection<Entry>, site: Site, lang: String, query: String, job: Job? = null,
) = TranslationQuery.from(entries, lang, query, job).titles(site, job)

internal class LocalSearch(catalog: CatalogIndex, options: Options, locale: String) {
    val language = options.language(locale)
    val snapshots = catalog.snapshots
    private var previous: Pair<CatalogSnapshot, TranslationQuery>? = null

    private suspend fun search(query: String): TranslationQuery {
        if (query.isBlank()) return TranslationQuery.Empty
        val snapshot = snapshots.filterNotNull().first()
        return synchronized(this) {
            previous?.takeIf { it.first === snapshot && it.second.query == query }?.second
                ?: TranslationQuery(query, language, snapshot.searchRows).also { previous = snapshot to it }
        }
    }

    suspend fun matchingTitles(query: String) = matchingTitles(Site.R34, query)

    suspend fun matchingTitles(site: Site, query: String): List<Video> = withContext(Dispatchers.Default) {
        search(query).titles(site, coroutineContext.job).map { it.video }
    }

    suspend fun directAliases(site: Site, query: String): List<String> = withContext(Dispatchers.Default) {
        search(query).directAliases(site, coroutineContext.job)
    }

    suspend fun suggestions(site: Site, query: String): LocalSuggestions = withContext(Dispatchers.Default) {
        val index = search(query)
        val job = coroutineContext.job
        LocalSuggestions(index.names(site, "tag", job), index.titles(site, job), index.names(site, "category", job))
    }
}
