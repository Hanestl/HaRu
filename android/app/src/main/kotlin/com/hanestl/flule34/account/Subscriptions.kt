package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.translate.TranslationQuery
import com.hanestl.flule34.translate.rememberTranslationQuery
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

@Composable
private fun rememberSubscriptionGridState(
    pages: ShelfPages, tasks: Tasks, active: Boolean, count: Int, columns: Int,
): LazyGridState {
    val state = rememberLazyGridState()
    val prefetch = app().prefs.getBoolean("prefetch", true)
    val ready = active && pagingForeground() && pages.number > 0 && !pages.end && !pages.needsSubscriptionRefill &&
        !tasks.busy && tasks.error == 0
    LaunchedEffect(state, pages, ready, pages.number, count, columns, prefetch) {
        if (!ready) return@LaunchedEffect
        snapshotFlow {
            val layout = state.layoutInfo
            // Wait for this page to be measured: header, authors, full-width footer.
            val last = layout.visibleItemsInfo.lastOrNull()?.index
            val trigger = if (prefetch) count - 2 * columns else count + 1
            layout.totalItemsCount == count + 2 && last != null && last >= trigger
        }.first { it }
        pages.requestNext(tasks)
    }
    return state
}

@Composable
private fun SubscriptionProgress(tasks: Tasks) {
    if (tasks.busy && !tasks.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
}

// Only category subscriptions carry a translatable directory key. Do not treat a
// same-named author, playlist or channel as a category, or a slug as a video ID.
internal fun visibleRuleSubscriptions(items: List<CollectionItem>, query: String,
                                      translations: TranslationQuery, job: Job? = null): List<CollectionItem> {
    val term = query.trim()
    if (term.isEmpty()) return items
    return items.filter { item ->
        job?.ensureActive()
        item.name.contains(term, ignoreCase = true) || (item.path.startsWith("/categories/") &&
            translations.matches(Site.R34, "category", item.name, item.path.removePrefix("/categories/").trimEnd('/')))
    }
}

internal fun visibleHanimeArtists(
    items: List<CollectionItem>, query: String, byName: Boolean, job: Job? = null,
): List<CollectionItem> {
    val term = query.trim().lowercase()
    val matches = if (term.isEmpty()) items else items.filter {
        job?.ensureActive()
        it.name.lowercase().contains(term)
    }
    return if (byName) matches.sortedBy { job?.ensureActive(); it.name } else matches
}

private class SubscriptionRows(val items: List<CollectionItem>, val page: Int, val rows: List<CollectionItem>)

// A new page or query must not briefly look like a measured empty page and request more.
// Updating only timestamps keeps the previous order visible until the next sort is ready.
@Composable
private fun rememberSubscriptions(
    pages: ShelfPages, items: List<CollectionItem>, query: String, order: SubscriptionOrder,
    translations: TranslationQuery = TranslationQuery.Empty, hanime: Boolean = false,
): SubscriptionRows? {
    val page = pages.number
    if (items.isEmpty() || order == SubscriptionOrder.ADDED && query.isBlank()) {
        return SubscriptionRows(items, page, items)
    }
    val stamps = if (order == SubscriptionOrder.UPDATED) pages.subscriptionStamps.toMap() else emptyMap()
    var result by remember(pages, query, translations) { mutableStateOf<SubscriptionRows?>(null) }
    LaunchedEffect(pages, page, items, query, order, translations, stamps, hanime) {
        val rows = withContext(Dispatchers.Default) {
            val job = coroutineContext.job
            if (hanime) return@withContext visibleHanimeArtists(items, query, order == SubscriptionOrder.NAME, job)
            val matches = visibleRuleSubscriptions(items, query, translations, job)
            when (order) {
                SubscriptionOrder.ADDED -> matches
                SubscriptionOrder.NAME -> matches.sortedBy { job.ensureActive(); it.name.lowercase() }
                SubscriptionOrder.UPDATED -> matches.sortedByDescending { job.ensureActive(); stamps[it.id]?.published }
            }
        }
        result = SubscriptionRows(items, page, rows)
    }
    // Keep the scroll anchor on append, but never keep removed rows after a refresh or unfollow.
    return result?.takeIf { it.items == items || it.page < page }
}

@Composable
internal fun HanimeArtists(
    pages: ShelfPages, tasks: Tasks, columns: Int, open: (CollectionItem) -> Unit, active: Boolean,
    appendStatus: @Composable () -> Unit, unfollow: (CollectionItem) -> Unit,
) {
    val items = pages.content.items
    var query by rememberSaveable { mutableStateOf("") }
    var byName by rememberSaveable { mutableStateOf(false) }
    val order = if (byName) SubscriptionOrder.NAME else SubscriptionOrder.ADDED
    val result = rememberSubscriptions(pages, items, query, order, hanime = true)
    val artists = result?.rows.orEmpty()
    val state = rememberSubscriptionGridState(pages, tasks, active && result?.page == pages.number, artists.size, columns)
    if (result == null && state.awaitingRestoredRows()) return
    val compact = columns == 2
    val margin = if (compact) 7.dp else 12.dp
    val focus = LocalFocusManager.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val emptyHeight = (maxHeight - 64.dp).coerceAtLeast(0.dp)
        TopLazyGrid(GridCells.Fixed(if (compact) 2 else 1), Modifier.fillMaxSize(), state = state,
            contentPadding = PaddingValues(start = margin, end = margin, bottom = if (artists.isEmpty()) 0.dp else 24.dp)) {
            item(key = "hanime:header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                var expanded by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp - margin, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LibrarySearchField(query, R.string.subscription_search, Modifier.weight(1f), clearLabel = null) { query = it }
                    Box {
                        Tool(Icons.AutoMirrored.Filled.Sort, R.string.feed_sort) {
                            focus.clearFocus()
                            expanded = true
                        }
                        DropdownMenu(expanded, { expanded = false }) {
                            for (name in listOf(false, true)) {
                                val label = if (name) R.string.subs_local_name else R.string.shelf_default_order
                                DropdownMenuItem(text = { Text(stringResource(label)) },
                                    leadingIcon = { RadioButton(byName == name, null) },
                                    onClick = { byName = name; expanded = false })
                            }
                        }
                    }
                }
            }
            items(artists, key = { it.id }, contentType = { "artist" }) { artist ->
                val cell = if (compact) Modifier.padding(5.dp) else Modifier.padding(bottom = 8.dp)
                Card(onClick = { open(artist) }, modifier = cell.fillMaxWidth()) {
                    Row(Modifier.subscriptionRow(compact), verticalAlignment = Alignment.CenterVertically) {
                        SiteAvatar(Site.HANIME, artist.image, if (compact) 38 else 44, Icons.Outlined.PersonOutline)
                        Spacer(Modifier.width(if (compact) 6.dp else 12.dp))
                        Text(artist.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        UnsubscribeIcon(artist.name, !tasks.busy && !pages.needsSubscriptionRefill) {
                            focus.clearFocus()
                            unfollow(artist)
                        }
                    }
                }
            }
            item(key = "hanime:footer", span = { GridItemSpan(maxLineSpan) }, contentType = "footer") {
                SubscriptionProgress(tasks)
                appendStatus()
                if (result == null && !tasks.busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (result != null && artists.isEmpty() && pages.end) {
                    Box(Modifier.fillMaxWidth().heightIn(min = emptyHeight), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.libscope_no_artists), textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

private enum class SubscriptionOrder(val label: Int) {
    ADDED(R.string.subscription_added), NAME(R.string.subs_local_name), UPDATED(R.string.subs_local_updated),
}

@Composable
internal fun SubscriptionBrowser(
    pages: ShelfPages, tasks: Tasks, columns: Int, open: (CollectionItem) -> Unit,
    unfollow: (CollectionItem) -> Unit,
    cache: SubscriptionActivityCache? = null, active: Boolean = true,
    avatars: SubscriptionAvatars? = null,
    appendStatus: @Composable () -> Unit = {},
    recent: suspend (CollectionItem) -> List<Video>,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(SubscriptionOrder.ADDED) }
    var expanded by remember { mutableStateOf(false) }
    val items = pages.content.items
    val stamps = pages.subscriptionStamps
    var failed by remember(cache) { mutableStateOf(emptySet<String>()) }
    var checkedSources by remember(items, cache) { mutableStateOf<Int?>(null) }
    val needsPages = query.isNotBlank() || order != SubscriptionOrder.ADDED
    var extraPages by rememberSaveable(needsPages) { mutableIntStateOf(0) }
    val foreground = active && pagingForeground()
    val autoLoad = foreground && needsPages && extraPages < 5 && !pages.end && !pages.needsSubscriptionRefill
    LaunchedEffect(autoLoad, pages.number, tasks.busy, tasks.error) {
        if (autoLoad && pages.number > 0 && !tasks.busy && tasks.error == 0) {
            delay(250)
            tasks.launchRead {
                pages.load(pages.number + 1)
                extraPages++
            }
        }
    }
    LaunchedEffect(foreground, order, items, autoLoad, failed.isEmpty(), cache) {
        if (!foreground || order != SubscriptionOrder.UPDATED || autoLoad) return@LaunchedEffect
        val session = cache?.open()
        val now = System.currentTimeMillis() / 1000
        if (session != null) {
            val restored = session.read(items.map { it.id }, now)
            pages.restoreStamps(restored, now, session.sameGeneration(pages.stampSession))
        }
        pages.stampSession = session
        val pending = items.filter { stamps[it.id]?.fresh(now) != true && it.id !in failed }
        if (pending.isEmpty()) return@LaunchedEffect
        var checkedCount = items.size - pending.size
        checkedSources = checkedCount
        val missed = mutableSetOf<String>()
        val fetched = mutableMapOf<String, SubscriptionStamp>()
        try {
            for (batch in pending.chunked(4)) {
                val results = batch.map { item ->
                    async {
                        try {
                            val videos = recent(item)
                            val checked = System.currentTimeMillis() / 1000
                            val age = videos.minOfOrNullPublishedAge(checked)
                            item.id to SubscriptionStamp(checked, age?.let { checked - it })
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll()
                for ((i, result) in results.withIndex()) {
                    if (result == null) missed += batch[i].id else {
                        fetched[result.first] = result.second
                        stamps[result.first] = result.second
                    }
                }
                checkedCount += batch.size
                checkedSources = checkedCount
                if (results.all { it == null }) {
                    missed += pending.filterNot { it.id in fetched }.map { it.id }
                    break
                }
            }
            session?.write(fetched)
            failed = failed + missed
        } finally { checkedSources = null }
    }
    val translations = rememberTranslationQuery(query)
    val result = rememberSubscriptions(pages, items, query, order, translations)
    val visible = result?.rows.orEmpty()
    val state = rememberSubscriptionGridState(pages, tasks, active && !autoLoad && result?.page == pages.number,
        visible.size, columns)
    if (result == null && state.awaitingRestoredRows()) return
    val focus = LocalFocusManager.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val emptyHeight = (maxHeight - 90.dp).coerceAtLeast(0.dp)
        SubscriptionGrid(visible, columns, !tasks.busy && !pages.needsSubscriptionRefill, open, unfollow,
            state = state, avatars = avatars, active = active, header = {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                LibrarySearchField(query, R.string.subscription_search, Modifier.weight(1f)) { query = it }
                Box {
                    Tool(Icons.AutoMirrored.Filled.Sort, R.string.feed_sort) {
                        focus.clearFocus()
                        expanded = true
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        SubscriptionOrder.entries.forEach { choice ->
                            DropdownMenuItem(text = { Text(stringResource(choice.label)) },
                                leadingIcon = { RadioButton(choice == order, null) },
                                onClick = { order = choice; expanded = false })
                        }
                    }
                }
            }
            if (order == SubscriptionOrder.UPDATED) {
                val checked = checkedSources
                if ((autoLoad && tasks.error == 0) || checked != null) {
                    val message = if (autoLoad || checked == null) stringResource(R.string.libscope_rule_updates_loading)
                        else stringResource(R.string.libscope_rule_updates_progress, checked, items.size)
                    Text(message, Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 10.dp))
                }
                if (failed.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.subscription_partial), Modifier.weight(1f))
                    TextButton({ failed = emptySet() }) { Text(stringResource(R.string.account_retry)) }
                }
            }
        }) {
            if (result == null && !tasks.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (result != null && visible.isEmpty() && items.isNotEmpty() && pages.end) {
                Box(Modifier.fillMaxWidth().heightIn(min = emptyHeight), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.libscope_no_artists), textAlign = TextAlign.Center)
                }
            }
            SubscriptionProgress(tasks)
            appendStatus()
        }
    }
}

// Measuring just a header and footer clamps a restored deep anchor to the top. Do not
// read the scroll position during normal scrolling, or detach a focused search field.
@Composable
private fun LazyGridState.awaitingRestoredRows(): Boolean {
    val waiting by remember(this) {
        derivedStateOf { firstVisibleItemIndex > 0 && layoutInfo.totalItemsCount == 0 }
    }
    if (waiting) LinearProgressIndicator(Modifier.fillMaxWidth())
    return waiting
}

private fun List<Video>.minOfOrNullPublishedAge(now: Long): Long? =
    mapNotNull { publishedAge(it.publishedLabel, now) }.minOrNull()

@Composable
private fun SubscriptionAvatar(
    item: CollectionItem, avatars: SubscriptionAvatars, state: LazyGridState, active: Boolean,
    diameter: Int, icon: androidx.compose.ui.graphics.vector.ImageVector,
) = key(item.path, item.image, avatars, avatars.generation) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val pixels = with(androidx.compose.ui.platform.LocalDensity.current) { diameter.dp.roundToPx() }
    val generation = remember { avatars.generation }
    var image by remember { mutableStateOf(avatars.cached(item.path) ?: item.image) }
    var broken by remember { mutableStateOf<String?>(null) }
    if (active) {
        LaunchedEffect(state, broken) {
            // Precomposition during a fling must not fetch profiles. The old bitmap stays visible
            // until the refreshed URL has also been decoded successfully by the same image loader.
            delay(200)
            snapshotFlow {
                !state.isScrollInProgress && state.layoutInfo.visibleItemsInfo.any { it.key == item.id }
            }.first { it }
            val resolved = avatars.resolve(item, broken, generation) { url ->
                val request = siteAvatarRequest(context, Site.R34, url, cacheOnDisk = persistentAvatar(url))
                    .newBuilder().size(pixels).build()
                coil3.SingletonImageLoader.get(context).execute(request) is coil3.request.SuccessResult
            }
            if (resolved.isNotBlank() && generation == avatars.generation) image = resolved
        }
    }
    val requested = image
    val cacheOnDisk = remember(requested) { persistentAvatar(requested) }
    SiteAvatar(Site.R34, requested, diameter, icon, cacheOnDisk = cacheOnDisk, onImageError = {
        if (image == requested && broken == null) broken = requested
    })
}

// Keep the full touch target and let text wrap rather than enforcing a fixed card ratio.
private fun Modifier.subscriptionRow(compact: Boolean) = fillMaxWidth().padding(
    start = if (compact) 8.dp else 14.dp, end = if (compact) 2.dp else 6.dp,
    top = 8.dp, bottom = 8.dp,
)

@Composable
internal fun SubscriptionGrid(
    subscriptions: List<CollectionItem>, columns: Int, enabled: Boolean,
    open: (CollectionItem) -> Unit, unfollow: (CollectionItem) -> Unit,
    header: (@Composable () -> Unit)? = null,
    state: LazyGridState = rememberLazyGridState(),
    avatars: SubscriptionAvatars? = null, active: Boolean = true,
    footer: @Composable () -> Unit,
) {
    val compact = columns == 2
    val focus = LocalFocusManager.current
    val margin = if (compact) 7.dp else 12.dp
    TopLazyGrid(GridCells.Fixed(if (compact) 2 else 1), Modifier.fillMaxSize(), state = state,
        contentPadding = PaddingValues(start = margin, end = margin, bottom = 24.dp)) {
        if (header != null) item(key = "subscriptions:header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp - margin).padding(bottom = 2.dp)) { header() }
        }
        items(subscriptions, key = { it.id }, contentType = { "subscription" }) { item ->
            val kind = item.path.substringAfter('/').substringBefore('/')
            val (label, icon) = when (kind) {
                "categories" -> R.string.feed_category to Icons.Outlined.Category
                "models" -> R.string.feed_model to Icons.Outlined.Brush
                "members" -> R.string.translate_user to Icons.Outlined.PersonOutline
                "playlists" -> R.string.account_lists to Icons.AutoMirrored.Filled.PlaylistPlay
                else -> R.string.feed_channel to Icons.Outlined.LiveTv
            }
            val canUnfollow = kind == "members" || kind == "models" || kind == "categories"
            val cell = if (compact) Modifier.padding(5.dp) else Modifier.padding(bottom = 8.dp)
            Card(onClick = { open(item) }, modifier = cell.fillMaxWidth()) {
                Row(Modifier.subscriptionRow(compact), verticalAlignment = Alignment.CenterVertically) {
                    val diameter = subscriptionAvatarDp(compact)
                    if ((kind == "models" || kind == "members") && avatars != null) {
                        SubscriptionAvatar(item, avatars, state, active, diameter, icon)
                    } else SiteAvatar(Site.R34, item.image, diameter, icon)
                    Spacer(Modifier.width(if (compact) 6.dp else 12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(2.dp))
                        Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (canUnfollow) UnsubscribeIcon(item.name, enabled) {
                        focus.clearFocus()
                        unfollow(item)
                    }
                }
            }
        }
        item(key = "subscriptions:footer", span = { GridItemSpan(maxLineSpan) }, contentType = "footer") { footer() }
    }
}
