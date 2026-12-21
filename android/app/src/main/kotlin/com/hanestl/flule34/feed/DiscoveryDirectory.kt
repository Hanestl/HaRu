package com.hanestl.flule34.feed

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.translate.TranslatedContent
import com.hanestl.flule34.translate.rememberTranslationQuery
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.loadIssue
import kotlinx.coroutines.*

@Composable
internal fun Directory(app: HaruApp, state: FeedState, site: Site, verify: (() -> Unit) -> Unit) {
    if (site == Site.HANIME) {
        val lang = language()
        val sections = listOf(Triple(stringResource(R.string.feed_sort), "sort", HanimeOptions.sort), Triple(stringResource(R.string.feed_category), "genre", HanimeOptions.genre.drop(1)),
            Triple(stringResource(R.string.feed_tag), "tags[]", HanimeOptions.tags), Triple(stringResource(R.string.feed_brands), "brands[]", HanimeOptions.brands))
        val text = state.directoryText.trim()
        val translated = rememberTranslationQuery(text)
        val filtered = remember(translated, text, lang) {
            sections.map { (title, key, options) ->
                val kind = when (key) { "genre" -> "category"; "tags[]" -> "tag"; else -> "" }
                Triple(title, key, options.filter { option ->
                    option.matches(text) || kind.isNotEmpty() && translated.matches(site, kind, option.value)
                })
            }
        }
        TopLazyColumn(Modifier.fillMaxSize(), state = state.hanDirectoryScroll, contentPadding = PaddingValues(horizontal = 14.dp)) {
            filtered.forEach { (title, key, matches) ->
                if (matches.isNotEmpty()) item { Label(title) }
                items(matches) { option ->
                    ListItem(headlineContent = { Text(option.label(lang)) }, leadingContent = { Icon(Icons.Default.Tag, null) },
                        modifier = Modifier.clickable { state.openDirectorySearch(key, option.value) })
                }
            }
            if (filtered.all { it.third.isEmpty() }) item { Text(stringResource(R.string.feed_empty)) }
        }
        return
    }
    if (state.ranking == RankingRoute.Artists) {
        DirectoryResults(app, state, "rank", state.artistText.trim(), verify)
        return
    }
    DirectoryTabs(state)
    DirectoryResults(app, state, state.directory, state.directoryText.trim(), verify)
}

@Composable
internal fun DirectoryTabs(state: FeedState) {
    val focus = LocalFocusManager.current
    val kinds = listOf("tag", "category", "model", "channel")
    val labels = listOf(R.string.feed_tag, R.string.feed_category, R.string.feed_model, R.string.feed_channel,
        R.string.feed_rankings).map { stringResource(it) }
    ChannelTabs(labels, kinds.indexOf(state.directory)) { index ->
        if (index != kinds.indexOf(state.directory)) focus.clearFocus()
        if (index == kinds.size) state.ranking = RankingRoute.Menu else state.selectDirectory(kinds[index])
    }
}

internal enum class RankingRoute { Menu, Artists }

@Composable
internal fun RankingsPage(state: FeedState, back: () -> Unit) {
    Section(R.string.feed_rankings, back) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RankingTile(Icons.Outlined.LocalFireDepartment, R.string.feed_rank_popular, R.string.feed_rank_popular_hint) { title ->
                state.open(DiscoveryItem("popular", title, "/most-popular/", "tag"), Filters().set("sort_by", "video_viewed"))
            }
            RankingTile(Icons.Outlined.StarOutline, R.string.feed_rank_rated, R.string.feed_rank_rated_hint) { title ->
                state.open(DiscoveryItem("top-rated", title, "/top-rated/", "tag"), Filters().set("sort_by", "rating"))
            }
            RankingTile(Icons.Outlined.Brush, R.string.feed_ranking, R.string.feed_rank_artist_hint) {
                state.ranking = RankingRoute.Artists
            }
        }
    }
}

@Composable
private fun RankingTile(icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, hint: Int, open: (String) -> Unit) {
    val label = stringResource(title)
    Card(onClick = { open(label) }, shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        ListItem(headlineContent = { Text(label) }, supportingContent = { Text(stringResource(hint)) },
            leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.Default.ChevronRight, null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
    }
}

internal class DirectoryCache(private val disk: PageSnapshotStore? = PageSnapshots.store) {
    private var generation = disk?.generation
    private var source: Pair<String, Int>? = null
    private var directory = DirectoryPage()
    private var suggestion: Pair<Pair<String, List<String>>, DirectoryPage>? = null

    fun get(section: String, text: String, revision: Int, aliases: List<String> = emptyList()): DirectoryPage {
        val key = section to revision
        if (source != key || generation != disk?.generation || directory.expiredAtTop()) {
            val verified = source != null && source?.second != revision
            source = key
            generation = disk?.generation
            directory = DirectoryPage(disk, disk?.directoryKey(section), !verified)
            suggestion = null
        }
        if (section == "channel" || text.isBlank()) return directory
        val query = text to aliases
        return suggestion?.takeIf { it.first == query }?.second
            ?: DirectoryPage().also { suggestion = query to it }
    }
}

internal class DirectoryPage(
    private val disk: PageSnapshotStore? = null, private val slot: String? = null,
    restore: Boolean = true, private val clock: () -> Long = System::currentTimeMillis,
) {
    val scroll = androidx.compose.foundation.lazy.LazyListState()
    var results by mutableStateOf<List<DiscoveryItem>>(emptyList())
        private set
    var page by mutableIntStateOf(1)
        private set
    var more by mutableStateOf(true)
        private set

    private var loadedAt: Long? = null
    private val generation = disk?.generation ?: 0L
    init {
        if (restore) disk?.lookup(slot, DIRECTORY_LIFETIME)?.let { saved ->
            results = saved.directory
            page = 2
            more = !saved.end
            loadedAt = saved.saved
        }
    }

    fun expiredAtTop() = loadedAt?.let { clock() - it !in 0L until DIRECTORY_LIFETIME } == true &&
        !scroll.canScrollBackward

    fun restart(keepVisible: Boolean = false) {
        if (!keepVisible) results = emptyList()
        page = 1
        more = true
    }

    fun visible(filter: String): List<DiscoveryItem> {
        val term = filter.trim()
        return if (term.isEmpty()) results else results.filter { it.title.contains(term, ignoreCase = true) }
    }

    fun accept(index: Int, incoming: List<DiscoveryItem>, paged: Boolean) {
        val previous = if (index == 1) emptyList() else results
        val ids = previous.mapTo(mutableSetOf()) { it.id }
        val paths = previous.mapTo(mutableSetOf()) { it.path }
        val additions = incoming.filter { item ->
            val duplicate = (item.id.isNotBlank() && item.id in ids) || (item.path.isNotBlank() && item.path in paths)
            if (!duplicate) {
                ids.add(item.id)
                paths.add(item.path)
            }
            !duplicate
        }
        more = paged && additions.isNotEmpty()
        results = previous + additions
        page = index + 1
        if (index == 1) {
            loadedAt = clock()
            disk?.save(slot, PageHead(directory = results, end = !more), generation)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DirectoryResults(app: HaruApp, state: FeedState, section: String, text: String, verify: (() -> Unit) -> Unit,
                              fetch: suspend (String, String, Int) -> List<DiscoveryItem> = { kind, query, index ->
                                  if (query.isNotEmpty()) app.api.suggestions(query, kind)
                                  else app.api.directory(kind, index, if (section == "rank") "/top-model/" else "")
                              }) {
    val kind = if (section == "rank") "model" else section
    val query = if (kind == "channel") "" else text.trim()
    val search = query.isNotEmpty()
    val translated = rememberTranslationQuery(query)
    val aliases = translated.rememberDirectoryAliases(kind)
    if (aliases == null) {
        Box(Modifier.fillMaxSize().padding(16.dp)) { SearchResultSkeleton() }
        return
    }
    if (search && query.length < 2 && aliases.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.feed_minchars)) }
        return
    }
    key(section, query, state.verificationRevision, aliases, state.generations?.collectAsState()?.value) {
        val data = remember {
            val cache = if (section == "rank") state.artistCache else state.directoryCache
            cache.get(section, query, state.verificationRevision, aliases)
        }
        val scroll = data.scroll
        val local = if (kind == "channel") text else ""
        val rows = remember(data.results, local) { data.visible(local) }
        val latestFetch by rememberUpdatedState(fetch)
        var issue by remember { mutableStateOf<LoadIssue?>(null) }
        var revision by remember { mutableIntStateOf(0) }
        var refreshing by remember { mutableStateOf(false) }
        LaunchedEffect(revision) {
            // Verification returns to this cursor even if dismissing the dialog changed
            // the viewport. Subsequent appends still require a visible boundary.
            var retryPage = if (issue != null && !refreshing) data.page else null
            issue = null
            if (refreshing) data.restart(keepVisible = true)
            if (search && revision == 0) delay(300)
            snapshotFlow { scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index to data.page }.collect { (last, index) ->
                if (issue != null || !data.more ||
                    (index != retryPage && index > 1 && (last ?: 0) < data.results.size - 3)) return@collect
                retryPage = null
                try {
                    val incoming = if (search) translatedSuggestions(query, kind, aliases) { term, group ->
                        latestFetch(group, term, index)
                    } else latestFetch(kind, query, index)
                    ensureActive()
                    data.accept(index, incoming, paged = !search && kind != "channel")
                } catch (e: Exception) {
                    ensureActive()
                    issue = e.loadIssue()
                } finally {
                    if (isActive) refreshing = false
                }
            }
        }
        val hidden = app.prefs.getBoolean("blurThumbnails", false)
        val failure = issue
        val retry: () -> Unit = { if (issue != null) revision++ }
        val refreshFailure = failure != null && data.page == 1 && data.results.isNotEmpty()
        if (data.results.isEmpty() && (failure != null || data.page == 1)) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                if (failure != null) RetryLine(failure, verify, retry) else CircularProgressIndicator()
            }
        } else {
            val content: @Composable () -> Unit = {
                TopLazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp)) {
                    items(rows, key = { "entry:" + it.path.ifBlank { it.id } }, contentType = { "directory" }) { item ->
                        DirectoryItem(item, hidden) { state.open(item) }
                    }
                    if (!refreshFailure) item(key = "footer", contentType = "footer") {
                        when {
                            failure != null -> RetryLine(failure, verify, retry)
                            rows.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = 156.dp), contentAlignment = Alignment.Center) {
                                Text(if (search) stringResource(R.string.feed_directory_no_match, query, kindLabel(kind))
                                    else stringResource(R.string.feed_directory_no_loaded))
                            }
                            !search && !data.more -> Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.feed_end))
                            }
                            data.more -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            Column(Modifier.fillMaxSize()) {
                if (failure != null && refreshFailure) {
                    val verifyPage: (() -> Unit)? = if (failure == LoadIssue.VERIFY) { { verify(retry) } } else null
                    RefreshFailure(failure, verifyPage, retry)
                }
                if (search) content() else androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                    isRefreshing = refreshing, onRefresh = {
                        if (!refreshing) { refreshing = true; revision++ }
                    }, modifier = Modifier.fillMaxSize(),
                ) { content() }
            }
        }
    }
}

@Composable
internal fun RetryLine(issue: LoadIssue, verify: (() -> Unit) -> Unit, retry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(issue.messageId), Modifier.weight(1f))
        TextButton(onClick = retry) { Text(stringResource(R.string.feed_retry)) }
        if (issue == LoadIssue.VERIFY) TextButton(onClick = { verify(retry) }) { Text(stringResource(R.string.feed_verify)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RefreshFailure(issue: LoadIssue, verify: (() -> Unit)?, retry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End) {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(issue.messageId), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.feed_previous_content), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = retry) { Text(stringResource(R.string.feed_retry)) }
            if (verify != null) TextButton(onClick = verify) { Text(stringResource(R.string.feed_verify)) }
        }
    }
}

@Composable
internal fun DirectoryItem(item: DiscoveryItem, hidden: Boolean, open: () -> Unit) {
    val icon = when (item.kind) {
        "category" -> Icons.Outlined.Category
        "model" -> Icons.Outlined.Brush
        "channel" -> Icons.Outlined.LiveTv
        else -> Icons.Default.Tag
    }
    TranslatedContent(item.title, Site.R34, item.kind) { title, edit ->
        val gesture = if (edit == null) Modifier.clickable(onClick = open) else Modifier.combinedClickable(
            onClick = open, onLongClickLabel = stringResource(R.string.translate_edit), onLongClick = edit,
        )
        Card(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Row(gesture.fillMaxWidth().heightIn(min = 72.dp).padding(16.dp, 8.dp, 24.dp, 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SiteAvatar(Site.R34, item.thumbnail.takeUnless { hidden }, 40, icon)
                Column(Modifier.weight(1f)) {
                    ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                        Text(title)
                    }
                    val subtitle = if (item.total > 0) pluralStringResource(R.plurals.rule_directory_videos, item.total, item.total)
                        else kindLabel(item.kind)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
