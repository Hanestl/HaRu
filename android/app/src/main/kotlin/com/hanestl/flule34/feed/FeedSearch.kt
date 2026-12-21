package com.hanestl.flule34.feed

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.hanestl.flule34.translate.TranslatedText
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.loadIssue
import com.hanestl.flule34.translate.LocalSearch
import com.hanestl.flule34.translate.LocalSuggestions
import com.hanestl.flule34.translate.Translations
import com.hanestl.flule34.translate.normalize
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.hanestl.flule34.translate.rememberTranslationQuery

@Composable
internal fun CollectionConditions(state: FeedState) {
    val filters = state.collectionFilters
    val rating = filters.fields["minRating"]
    val votes = filters.fields["minRatingVotes"]
    if (filters.entities.isEmpty() && rating == null && votes == null) return
    val order = listOf("tag", "model", "category")
    val entries = filters.entities.sortedWith(compareBy<Entity> { it.excluded }.thenBy { order.indexOf(it.kind) })
    LazyRow(contentPadding = PaddingValues(12.dp, 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        items(entries, key = { "entity:${it.kind}:${it.id}" }, contentType = { "condition" }) { entity ->
            ConditionChip {
                Row(Modifier.widthIn(max = 240.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (entity.excluded) Text(stringResource(R.string.feed_collection_exclude, ""))
                    TranslatedText(entity.name, Modifier.weight(1f, fill = false), maxLines = 1, kind = entity.kind)
                }
                IconButton(onClick = { state.collectionFilters = filters.toggle(entity) }, Modifier.size(40.dp)) {
                    Icon(Icons.Default.Close, stringResource(R.string.feed_remove), Modifier.size(18.dp))
                }
            }
        }
        if (rating != null) item("rating", contentType = "value") { ConditionChip { Text(stringResource(R.string.feed_collection_rating, rating), Modifier.padding(end = 12.dp)) } }
        if (votes != null) item("votes", contentType = "value") { ConditionChip { Text(stringResource(R.string.feed_collection_votes, votes), Modifier.padding(end = 12.dp)) } }
        item("clear", contentType = "clear") { TextButton(onClick = state::clearCollectionConditions) { Text(stringResource(R.string.feed_collection_clear)) } }
    }
}

@Composable
private fun ConditionChip(content: @Composable RowScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Row(Modifier.heightIn(min = 40.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
                content = content)
        }
    }
}

@Composable
internal fun ActiveFilters(filters: Filters, update: (Filters) -> Unit) {
    val lang = language()
    val labels = mapOf("flag1" to stringResource(R.string.feed_orientation), "flag2" to stringResource(R.string.feed_verified), "sort_by" to stringResource(R.string.feed_sort),
        "minRating" to stringResource(R.string.feed_rating), "minRatingVotes" to stringResource(R.string.feed_votes), "broad" to stringResource(R.string.feed_broad),
        "duration_from" to stringResource(R.string.feed_duration), "duration_to" to stringResource(R.string.feed_duration), "post_date_from" to stringResource(R.string.feed_from), "post_date_to" to stringResource(R.string.feed_to))
    val names = mapOf("post_date" to stringResource(R.string.feed_latest), "video_viewed" to stringResource(R.string.feed_views), "rating" to stringResource(R.string.feed_rated),
        "duration" to stringResource(R.string.feed_long), "pseudo_rand" to stringResource(R.string.feed_random))
    val han = remember(lang) { with(HanimeOptions) { (genre + sort + duration + date + tags + brands).associate { it.value to it.label(lang) } } }
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        filters.fields.forEach { (key, _) ->
            items(filters.values(key).distinct(), key = { "field:$key:$it" }, contentType = { "field" }) { value ->
                val label = when (key) {
                    "flag2", "broad" -> labels.getValue(key)
                    "duration_from", "duration_to" -> {
                        val bound = if (key.endsWith("from")) " ≥ " else " ≤ "
                        stringResource(R.string.feed_home_duration) + bound + value + " " + stringResource(R.string.feed_home_seconds)
                    }
                    "flag1" -> ContentOrientation.from(value).label()
                    "sort_by" -> names[value] ?: value
                    in labels -> "${labels[key]}: $value"
                    else -> han[value] ?: value
                }
                InputChip(true, { update(filters.toggle(key, value)) }, label = { Text(label) }, trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.feed_remove)) })
            }
        }
        items(filters.entities, key = { "entity:${it.kind}:${it.id}" }, contentType = { "entity" }) { entity ->
            InputChip(true, { update(filters.toggle(entity)) }, label = { Text((if (entity.excluded) "− " else "+ ") + entity.name) },
                trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.feed_remove)) })
        }
        item("clear", contentType = "clear") { TextButton(onClick = { update(Filters()) }) { Text(stringResource(R.string.feed_clear)) } }
    }
}

private suspend fun remote(app: HaruApp, query: String): List<DiscoveryItem> = supervisorScope {
    listOf("tag", "model", "category").map { kind ->
        async {
            try {
                Result.success(app.api.suggestions(query, kind))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                Result.failure(e)
            }
        }
    }.awaitAll().let { results ->
        if (results.all { it.isFailure }) results.first().getOrThrow()
        results.flatMap { it.getOrNull().orEmpty().take(6) }
    }
}

internal fun suggestionReady(text: String): Boolean = text.length >= 2 || text.any {
    it in '\u3040'..'\u30ff' || it in '\u3400'..'\u4dbf' || it in '\u4e00'..'\u9fff' ||
        it in '\uac00'..'\ud7af' || it in '\uf900'..'\ufaff'
}

@Composable
private fun SuggestionRows(items: List<DiscoveryItem>, limit: Int, open: (DiscoveryItem) -> Unit) {
    for (kind in listOf("tag", "category", "model")) {
        val group = items.filter { it.kind == kind }.distinctBy { it.path.ifBlank { it.id } }.take(limit)
        if (group.isEmpty()) continue
        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(kindLabel(kind), Modifier.width(52.dp), style = MaterialTheme.typography.labelMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(group, key = { it.path.ifBlank { it.id } }, contentType = { "suggestion" }) { item ->
                    AssistChip(onClick = { open(item) }, label = {
                        TranslatedText(item.title, maxLines = 1, kind = item.kind, suffix = " · ${compactCount(item.total.toString())}")
                    })
                }
            }
        }
    }
}

// Keep the website query intact. Localized directory and filter searches use the same
// bounded expansion, without ever sending a tag alias to model or channel endpoints.
internal suspend fun translatedSuggestions(
    query: String, kind: String, aliases: Collection<String>,
    fetch: suspend (String, String) -> List<DiscoveryItem>,
): List<DiscoveryItem> {
    val terms = buildList {
        if (query.length >= 2) add(query)
        if (kind == "tag" || kind == "category") addAll(aliases.asSequence()
            .map(String::trim).filter { it.length >= 2 && normalize(it) != normalize(query) }
            .distinctBy(::normalize).take(2).toList())
    }
    val rows = mutableListOf<DiscoveryItem>()
    var error: java.io.IOException? = null
    for (term in terms) {
        try {
            currentCoroutineContext().ensureActive()
            val items = reverseSearchSlots.withPermit { fetch(term, kind) }
            currentCoroutineContext().ensureActive()
            rows += items.filter { it.kind == kind }
        } catch (e: java.io.IOException) {
            currentCoroutineContext().ensureActive()
            if (term == query || e.blocksSearch()) throw e
            if (error == null) error = e
        }
    }
    if (rows.isEmpty()) error?.let { throw it }
    return rows.distinctBy { it.id.ifBlank { it.path } }
}

internal class SearchResults {
    // Shared only for one committed query. The overview and video sources may resolve
    // the same tag at the same time, but neither owns the other’s coroutine.
    private val requests = mutableMapOf<Pair<String, String>, Mutex>()
    private val responses = mutableMapOf<Pair<String, String>, List<DiscoveryItem>>()

    suspend fun lookup(
        text: String, kind: String, fetch: suspend (String, String) -> List<DiscoveryItem>,
    ): List<DiscoveryItem> {
        val key = text to kind
        val lock = synchronized(requests) { requests.getOrPut(key) { Mutex() } }
        return lock.withLock {
            synchronized(responses) { responses[key] } ?: fetch(text, kind).also { result ->
                currentCoroutineContext().ensureActive()
                synchronized(responses) { responses[key] = result }
            }
        }
    }

    val overviewScroll = ScrollState(0)
    val groups = listOf("tag", "category", "model").associateWith { Group() }

    class Group {
        val scroll = androidx.compose.foundation.lazy.LazyListState()
        var items by mutableStateOf<List<DiscoveryItem>?>(null)
        var failure by mutableStateOf<LoadIssue?>(null)
        var aliases: List<String> = emptyList()
        var retry by mutableIntStateOf(0)
    }
}

@Composable
internal fun SearchResultSkeleton() {
    val color = MaterialTheme.colorScheme.surfaceVariant
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        repeat(5) { index ->
            Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.size(36.dp).background(color, shape))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.fillMaxWidth(if (index % 2 == 0) .65f else .48f).height(16.dp).background(color, shape))
                    Spacer(Modifier.fillMaxWidth(.3f).height(12.dp).background(color, shape))
                }
            }
        }
    }
}

@Composable
internal fun SearchSuggestions(
    state: FeedState, verify: (() -> Unit) -> Unit, fetch: suspend (String, String) -> List<DiscoveryItem>,
) {
    val query = state.query
    val section = state.scope
    val results = state.searchResults
    val overview = section.isBlank()
    val translated = rememberTranslationQuery(query)
    for ((kind, group) in results.groups) {
        if (!overview && section != kind) continue
        LaunchedEffect(results, query, kind, group.retry, state.verificationRevision, translated) {
            val aliases = translated.directoryAliases(kind)
            if (group.items != null && group.aliases == aliases) return@LaunchedEffect
            group.aliases = aliases
            group.items = null
            group.failure = null
            try {
                val rows = translatedSuggestions(query, kind, aliases) { term, groupName ->
                    results.lookup(term, groupName, fetch)
                }
                ensureActive()
                group.items = rows.filter { it.kind == kind }.distinctBy { it.path.ifBlank { it.id } }
            } catch (e: Exception) {
                ensureActive()
                group.failure = e.loadIssue()
            }
        }
    }
    if (overview) {
        val items = results.groups.values.flatMap { it.items.orEmpty().take(5) }
        if (items.isNotEmpty()) Column(Modifier.height(108.dp).verticalScroll(results.overviewScroll).padding(horizontal = 16.dp)) {
            SuggestionRows(items, 5, state::open)
        }
        return
    }
    val group = results.groups[section] ?: return
    val items = group.items
    val failure = group.failure
    if (items.isNullOrEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            when {
                failure != null -> RetryLine(failure, verify) { group.retry++ }
                items == null -> SearchResultSkeleton()
                else -> Text(stringResource(R.string.feed_scope_empty, kindLabel(section)))
            }
        }
        return
    }
    key(group) {
        TopLazyColumn(Modifier.fillMaxSize(), state = group.scroll,
            contentPadding = PaddingValues(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 24.dp)) {
            items(items, key = { it.id.ifBlank { it.path } }, contentType = { "directory" }) { item ->
                Card(onClick = { state.open(item) }, modifier = Modifier.fillMaxWidth().padding(4.dp),
                    shape = RoundedCornerShape(8.dp)) {
                    ListItem(headlineContent = { TranslatedText(item.title, kind = item.kind) },
                        supportingContent = { Text(stringResource(R.string.feed_scope_total, compactCount(item.total.toString()))) },
                        leadingContent = {
                            val icon = when (item.kind) {
                                "category" -> Icons.Outlined.Category
                                "model" -> Icons.Outlined.Brush
                                else -> Icons.Default.Tag
                            }
                            Icon(icon, null)
                        }, trailingContent = { Icon(Icons.Default.ChevronRight, null) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
                }
            }
        }
    }
}

internal suspend fun resolveLocalTag(
    site: Site, original: String, kind: String = "tag", lookup: suspend (String) -> List<DiscoveryItem>,
): DiscoveryItem? {
    if (site != Site.R34) return null
    val canonical = normalize(original)
    return try {
        lookup(original).firstOrNull { it.kind == kind && normalize(it.title) == canonical }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

// Clearing focus disposes the suggestions. Keep only the selected lookup alive in its parent.
@Composable
internal fun rememberLocalTagAction(
    state: FeedState, site: Site, submit: (String) -> Unit, kind: String = "tag",
    lookup: suspend (String) -> List<DiscoveryItem>,
): (String) -> Unit = key(state, site, state.search, state.input, state.searchTimeline, state.scope, state.collection) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var pending by remember { mutableStateOf<Job?>(null) }
    val select: (String) -> Unit = { original ->
        pending?.cancel()
        val timeline = state.searchTimeline
        val draft = state.input
        val section = state.scope
        state.typing = false
        focus.clearFocus()
        pending = scope.launch {
            val item = resolveLocalTag(site, original, kind, lookup)
            ensureActive()
            // A response can beat recomposition. Even resubmitting identical text owns a new timeline.
            if (!state.search || state.collection != null || state.typing || state.input != draft ||
                state.searchTimeline !== timeline || state.scope != section) return@launch
            if (item == null) submit(original) else state.openLocalTag(item)
        }
    }
    select
}

@Composable
internal fun rememberLocalSearch(app: HaruApp): LocalSearch {
    val service = Translations.get(app)
    val options by service.options.collectAsState()
    val locale = language()
    return remember(service, options.target, locale) { LocalSearch(service.catalog, options, locale) }
}

internal suspend fun debouncedSuggestions(query: String, lookup: suspend (String) -> LocalSuggestions): LocalSuggestions {
    delay(150)
    return try {
        lookup(query)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        LocalSuggestions()
    }
}

@Composable
internal fun SearchAutocomplete(
    app: HaruApp, state: FeedState, site: Site, query: String, submit: (String) -> Unit, verify: (() -> Unit) -> Unit,
    onVideo: (Video) -> Unit, openTag: (String) -> Unit,
    local: (suspend (String) -> LocalSuggestions)? = null,
    fetch: suspend (String) -> List<DiscoveryItem> = { remote(app, it) },
    openCategory: (String) -> Unit = submit,
) = key(site, query, state.verificationRevision) {
    val focus = LocalFocusManager.current
    val search = rememberLocalSearch(app)
    val target = search.language
    var translations by remember(target) { mutableStateOf(LocalSuggestions()) }
    var localLoading by remember(target) { mutableStateOf(true) }
    var suggestions by remember { mutableStateOf<List<DiscoveryItem>>(emptyList()) }
    var issue by remember { mutableStateOf<LoadIssue?>(null) }
    val remoteEnabled = site == Site.R34 && query.length >= 2
    var loading by remember { mutableStateOf(remoteEnabled) }
    var revision by remember { mutableIntStateOf(0) }
    val snapshot by search.snapshots.collectAsState()
    LaunchedEffect(target, snapshot) {
        val result = debouncedSuggestions(query) { text ->
            local?.invoke(text) ?: search.suggestions(site, text)
        }
        ensureActive()
        translations = result
        localLoading = false
    }
    LaunchedEffect(revision) {
        if (!remoteEnabled) return@LaunchedEffect
        loading = true
        issue = null
        delay(350)
        try {
            suggestions = fetch(query).also { ensureActive() }
        } catch (e: Exception) {
            ensureActive()
            issue = e.loadIssue()
        } finally {
            loading = false
        }
    }
    val han = remember(translations) {
        if (site == Site.HANIME && suggestionReady(query)) hanimeMatches(query)
            .filterNot { (key, option) ->
                val translated = if (key == "genre") translations.categories else translations.tags
                translated.any { normalize(it.original) == normalize(option.value) }
            }.take(20) else emptyList()
    }
    if ((loading || localLoading) && issue == null && suggestions.isEmpty() && translations.isEmpty && han.isEmpty()) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (issue == null && suggestions.isEmpty() && translations.isEmpty && han.isEmpty()) {
        Text(stringResource(R.string.feed_no_suggestions), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    } else {
        val lang = language()
        val title = stringResource(R.string.feed_suggest)
        Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).semantics { paneTitle = title }
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 8.dp)) {
            issue?.let { RetryLine(it, verify) { revision++ } }
            for ((kind, entries) in listOf("tag" to translations.tags, "category" to translations.categories)) {
                for (tag in entries) {
                    ListItem(headlineContent = {
                        Text("${tag.translation} · ${tag.original}", style = MaterialTheme.typography.bodyMedium)
                    }, supportingContent = if (tag.matched == tag.translation) null else {
                        { Text(stringResource(R.string.feed_matched_alias, tag.matched)) }
                    }, leadingContent = { Icon(if (kind == "tag") Icons.Default.Tag else Icons.Outlined.Category, kindLabel(kind)) },
                        trailingContent = { Icon(Icons.Default.ChevronRight, null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.clickable {
                            if (site == Site.HANIME) {
                                val filter = hanimeFilter(kind, tag.original)
                                if (filter != null) {
                                    state.searchFilters = state.searchFilters.withHanimeOption(filter.first, filter.second.value)
                                    submit("")
                                } else submit(tag.original)
                            } else if (kind == "tag") openTag(tag.original) else openCategory(tag.original)
                        })
                }
            }
            translations.titles.forEach { (video, translated) ->
                ListItem(headlineContent = { Text(translated, style = MaterialTheme.typography.bodyMedium) },
                    supportingContent = { Text(stringResource(R.string.feed_learned_title, video.title)) },
                    leadingContent = { Icon(Icons.Outlined.Movie, null) },
                    trailingContent = { Icon(Icons.Default.ChevronRight, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable {
                        state.typing = false
                        focus.clearFocus()
                        onVideo(video)
                    })
            }
            SuggestionRows(suggestions, 6) { item ->
                focus.clearFocus()
                state.open(item)
            }
            han.forEach { (key, option) ->
                AssistChip(onClick = {
                    state.searchFilters = state.searchFilters.withHanimeOption(key, option.value)
                    submit("")
                }, label = { Text(option.label(lang)) })
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun SearchLanding(
    state: FeedState, site: Site, user: String?, submit: (String) -> Unit, verify: (() -> Unit) -> Unit,
    loadHistory: suspend (String) -> List<String>, delete: suspend (String, String) -> Unit,
    clear: suspend (String) -> Unit, privateMode: Boolean = false, popular: suspend () -> List<DiscoveryItem>,
) = key(site, user) {
    val scope = rememberCoroutineScope()
    val messages = remember { SnackbarHostState() }
    val deleteFailure = stringResource(R.string.feed_history_delete_failed)
    val clearFailure = stringResource(R.string.feed_history_clear_failed)
    var history by remember { mutableStateOf<List<String>?>(null) }
    var historyError by remember { mutableStateOf(false) }
    var historyRevision by remember { mutableIntStateOf(0) }
    var changing by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<List<DiscoveryItem>>(emptyList()) }
    var issue by remember { mutableStateOf<LoadIssue?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(site == Site.R34) }
    val owner = user?.takeIf { it.isNotBlank() }
    LaunchedEffect(historyRevision) {
        if (owner == null) return@LaunchedEffect
        historyError = false
        try {
            history = loadHistory(owner)
        } catch (e: Exception) {
            ensureActive()
            historyError = true
        }
    }
    fun remove(text: String?) {
        if (owner == null || changing) return
        changing = true
        scope.launch {
            try {
                if (text == null) clear(owner) else delete(text, owner)
                history = if (text == null) emptyList() else history.orEmpty() - text
            } catch (e: Exception) {
                ensureActive()
                scope.launch { messages.showSnackbar(if (text == null) clearFailure else deleteFailure) }
            } finally {
                changing = false
            }
        }
    }
    LaunchedEffect(revision, state.verificationRevision) {
        if (site != Site.R34) return@LaunchedEffect
        issue = null
        loading = true
        try {
            suggestions = popular().take(12)
        } catch (e: Exception) {
            ensureActive()
            issue = e.loadIssue()
        } finally {
            loading = false
        }
    }
    if (confirm && owner != null) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.feed_confirm)) },
        text = { Text(stringResource(if (owner == site.guestSearchKey) R.string.device_search_scope else R.string.feed_history_scope)) },
        confirmButton = { Button(onClick = { confirm = false; remove(null) }) { Text(stringResource(R.string.feed_clear)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.feed_cancel)) } })
    val language = language()
    Box(Modifier.fillMaxSize()) {
        TopLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 32.dp)) {
            item("history", contentType = "history") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.feed_history), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (!history.isNullOrEmpty()) TextButton(enabled = !changing, onClick = { confirm = true }) {
                        Text(stringResource(R.string.feed_clear))
                    }
                }
                when {
                    privateMode -> Text(stringResource(R.string.device_history_paused))
                    owner == null -> Text(stringResource(R.string.feed_home_history_login))
                    historyError -> LandingRetry(R.string.feed_failed) { historyRevision++ }
                    history == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    history.isNullOrEmpty() -> Text(stringResource(R.string.feed_home_history_empty))
                    else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        history.orEmpty().forEach { text ->
                            InputChip(selected = false, onClick = { submit(text) },
                                label = {
                                    // Keep the expanded close target away from short queries.
                                    Text(text, Modifier.widthIn(min = 48.dp).padding(end = 4.dp),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                trailingIcon = {
                                    Icon(Icons.Default.Close, stringResource(R.string.feed_remove),
                                        Modifier.clickable(enabled = !changing) { remove(text) }.padding(4.dp).size(18.dp))
                                })
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
            if (site == Site.HANIME) item("genres", contentType = "genres") {
                Text(stringResource(R.string.feed_category), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.feed_home_genre_hint), modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HanimeOptions.genre.drop(1).forEach { option ->
                        AssistChip(onClick = {
                            state.searchFilters = state.searchFilters.set("genre", option.value)
                            submit("")
                        }, label = { Text(option.label(language)) }, leadingIcon = { Icon(Icons.Default.Category, null, Modifier.size(18.dp)) })
                    }
                }
            } else item("popular", contentType = "popular") {
                Text(stringResource(R.string.feed_home_popular), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                when {
                    loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    issue == LoadIssue.VERIFY -> RetryLine(LoadIssue.VERIFY, verify) { revision++ }
                    issue != null -> LandingRetry(R.string.feed_popular_failed) { revision++ }
                    suggestions.isEmpty() -> Text(stringResource(R.string.feed_popular_empty))
                    else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        suggestions.forEach { tag ->
                            AssistChip(onClick = { state.open(tag) }, label = {
                                TranslatedText(tag.title, maxLines = 1, site = site, kind = "tag")
                            })
                        }
                    }
                }
            }
        }
        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun LandingRetry(message: Int, retry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(message), Modifier.weight(1f))
        TextButton(onClick = retry) {
            Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.feed_retry))
        }
    }
}
