package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.feed.FeedTile
import com.hanestl.flule34.feed.HanimeOptions
import com.hanestl.flule34.feed.language
import com.hanestl.flule34.network.hanimeArtistLink
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import com.hanestl.flule34.storage.LibraryVideoFiltersSheet
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal enum class RuleListSort(val label: Int) {
    SOURCE(R.string.shelf_default_order), NAME(R.string.libscope_name), COUNT(R.string.rule_directory_count),
}

internal fun visibleRulePlaylists(items: List<CollectionItem>, query: String, sort: RuleListSort): List<CollectionItem> {
    val term = query.trim().lowercase()
    val matches = items.filter { it.name.lowercase().contains(term) }
    return when (sort) {
        RuleListSort.SOURCE -> matches
        RuleListSort.NAME -> matches.sortedBy { it.name.lowercase() }
        RuleListSort.COUNT -> matches.sortedByDescending { it.videoCount ?: -1 }
    }
}

@Composable
internal fun RulePlaylistDirectory(items: List<CollectionItem>, enabled: Boolean, open: (CollectionItem) -> Unit,
                                  edit: (CollectionItem) -> Unit, delete: (CollectionItem) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(RuleListSort.SOURCE) }
    val visible = remember(items, query, sort) { visibleRulePlaylists(items, query, sort) }
    val focus = LocalFocusManager.current
    TopLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 6.dp, 12.dp, 24.dp)) {
        item {
            var menu by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibrarySearchField(query, R.string.rule_directory_search, Modifier.weight(1f)) { query = it }
                Box {
                    Tool(Icons.AutoMirrored.Filled.Sort, R.string.feed_sort) { focus.clearFocus(); menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        RuleListSort.entries.forEach { choice ->
                            DropdownMenuItem(text = { Text(stringResource(choice.label)) },
                                leadingIcon = { RadioButton(choice == sort, null) },
                                onClick = { sort = choice; menu = false })
                        }
                    }
                }
            }
        }
        if (visible.isEmpty()) item {
            Text(stringResource(R.string.rule_directory_no_match), Modifier.fillMaxWidth().padding(top = 44.dp),
                textAlign = TextAlign.Center)
        }
        items(visible, key = { it.id }) { item ->
            DirectoryPlaylistCard(item, enabled, { open(item) }, { edit(item) }, { delete(item) }, rule = true)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun DirectoryPlaylistCard(item: CollectionItem, enabled: Boolean, open: () -> Unit,
                                  edit: () -> Unit, delete: () -> Unit, rule: Boolean = false) {
    var menu by remember(item.id) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Card(onClick = open, modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (rule) {
                Surface(shape = androidx.compose.foundation.shape.CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistPlay, null, Modifier.padding(8.dp))
                }
            } else SiteAvatar(Site.HANIME, item.image, 48, Icons.AutoMirrored.Filled.PlaylistPlay)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.bodyLarge)
                item.videoCount?.let { count ->
                    Text(pluralStringResource(if (rule) R.plurals.rule_directory_videos else R.plurals.libscope_han_directory_count, count, count),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Box {
                Tool(Icons.Default.MoreVert, R.string.libscope_han_directory_actions, enabled) { focus.clearFocus(); menu = true }
                DropdownMenu(menu && enabled, { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.libscope_han_directory_edit)) },
                        onClick = { menu = false; edit() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.libscope_han_directory_delete)) },
                        onClick = { menu = false; delete() })
                }
            }
        }
    }
}

internal fun emptyVideoLabel(site: Site, shelf: Shelf): Int = when (shelf) {
    Shelf.HISTORY -> if (site == Site.HANIME) R.string.libscope_empty_han_history else R.string.libscope_empty_rule_history
    Shelf.FAVORITES -> R.string.libscope_empty_favorites
    Shelf.LIKES -> R.string.libscope_empty_likes
    Shelf.SAVED -> R.string.libscope_empty_saved
    Shelf.FOLLOWING -> R.string.libscope_empty_subscription
    Shelf.PLAYLISTS -> if (site == Site.HANIME) R.string.libscope_empty_han_playlist else R.string.libscope_empty_rule_playlist
    Shelf.UPDATES -> R.string.account_empty
}

@Composable
internal fun ShelfMessage(label: Int, showIcon: Boolean, filtered: Boolean = false, retry: Boolean = false,
                         onContinue: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (showIcon) {
                val icon = when {
                    retry -> Icons.Outlined.CloudOff
                    filtered -> Icons.Outlined.VisibilityOff
                    else -> Icons.Outlined.VideoLibrary
                }
                Icon(icon, null, Modifier.size(48.dp))
                Spacer(Modifier.height(16.dp))
            }
            Text(stringResource(label), textAlign = TextAlign.Center)
            if (onContinue != null) {
                Spacer(Modifier.height(16.dp))
                Button(onClick = onContinue) {
                    Text(stringResource(if (retry) R.string.account_retry else R.string.empty_clear_filters))
                }
            }
        }
    }
}

@Composable
internal fun ShelfVideoGrid(
    videos: List<Video>, columns: Int, hidden: Boolean, preview: Boolean, shelf: Shelf,
    open: (Video) -> Unit, onVideo: (Video) -> Unit, showPreview: (Video) -> Unit,
    remove: ((Video) -> Unit)?, queuePlayback: Boolean = false,
    onPlaylistRemoved: (Video, String) -> Unit = { _, _ -> },
    onNearEnd: () -> Unit = {}, footer: @Composable () -> Unit,
) {
    val grid = rememberLazyStaggeredGridState()
    val prefetch = app().prefs.getBoolean("prefetch", true)
    val threshold = with(LocalDensity.current) { (if (queuePlayback) 700.dp else 800.dp).roundToPx() }
    val requestNext by rememberUpdatedState(onNearEnd)
    val foreground = pagingForeground()
    LaunchedEffect(grid, threshold, prefetch, foreground) {
        if (!prefetch || !foreground) return@LaunchedEffect
        // Early prefetch only follows forward motion. The footer also works without a gesture.
        var previous = grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset
        snapshotFlow { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }.collect { position ->
            val forward = position.first > previous.first ||
                (position.first == previous.first && position.second > previous.second)
            previous = position
            if (!forward) return@collect
            val indicator = grid.scrollIndicatorState ?: return@collect
            if (indicator.contentSize - indicator.viewportSize - indicator.scrollOffset < threshold) requestNext()
        }
    }
    val removeLabel = when (shelf) {
        Shelf.FAVORITES -> R.string.card_unfavorite
        Shelf.LIKES -> R.string.card_unlike
        Shelf.SAVED -> R.string.card_unsave
        Shelf.PLAYLISTS -> if (queuePlayback) R.string.libscope_rule_playlist_remove else R.string.libscope_han_playlist_remove
        else -> R.string.account_remove
    }
    VideoMasonry(videos, columns, state = grid, footer = footer) { video, compact ->
        FeedTile(video, hidden, preview, open = { open(video) }, showPreview = { showPreview(video) },
            compact = compact, onVideo = onVideo, removeLabel = removeLabel,
            onPlaylistRemoved = { id -> onPlaylistRemoved(video, id) },
            removeFromLibrary = remove?.let { action -> { action(video) } })
    }
}

internal fun artistSourceOrder(path: String, language: String): String? {
    val sort = hanimeArtistLink(path)?.queryParameter("sort") ?: "最新上市"
    return HanimeOptions.sort.firstOrNull { it.value == sort }?.label(language)
}

@Composable
internal fun PlaylistSearch(
    filter: PlaylistFilter, showVotes: Boolean, update: (PlaylistFilter) -> Unit,
    ready: Boolean = false, hint: Int = R.string.playlist_search, play: (() -> Unit)? = null,
    history: Boolean = false, artist: CollectionItem? = null,
    onSubmit: () -> Unit = {}, onApply: (PlaylistFilter) -> Unit = update,
) {
    val focus = LocalFocusManager.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    if (expanded) {
        val sourceLabel = when {
            history -> stringResource(R.string.libscope_recent_history)
            play != null -> stringResource(R.string.playlist_order)
            artist != null -> artistSourceOrder(artist.path, language()) ?: stringResource(R.string.shelf_default_order)
            else -> stringResource(R.string.shelf_default_order)
        }
        LibraryVideoFiltersSheet(filter, if (play == null) R.string.libscope_filter_videos else R.string.libscope_filter_playlist,
            sourceLabel, fullOptions = showVotes, history = history,
            dismiss = { expanded = false }, update = onApply)
    }
    val inset = if (play == null) PaddingValues(start = 12.dp, top = 10.dp, end = 12.dp, bottom = 4.dp)
        else PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 6.dp)
    Row(Modifier.fillMaxWidth().padding(inset), verticalAlignment = Alignment.CenterVertically) {
        LibrarySearchField(filter.query, hint, Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(imeAction = if (play == null) ImeAction.Search else ImeAction.Done),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); onSubmit() }),
        ) { update(filter.copy(query = it)) }
        IconButton(onClick = { focus.clearFocus(); expanded = true }) {
            BadgedBox(badge = {
                if (filter.activeCount > 0) Badge { Text(filter.activeCount.toString()) }
            }) { Icon(Icons.Default.Tune, stringResource(R.string.feed_filter)) }
        }
        if (play != null) Tool(Icons.Default.PlayArrow, R.string.queue_start, ready, play)
    }
}

@Composable
internal fun DurationDialog(initial: DurationBounds, dismiss: () -> Unit, apply: (DurationBounds) -> Unit) {
    var from by rememberSaveable { mutableStateOf(initial.min?.toString().orEmpty()) }
    var to by rememberSaveable { mutableStateOf(initial.max?.toString().orEmpty()) }
    val result = DurationBounds.parse(from, to)
    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Number)
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.playlist_custom)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(from, { from = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.feed_from)) }, keyboardOptions = keyboard)
                OutlinedTextField(to, { to = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.feed_to)) }, keyboardOptions = keyboard)
                if (result == null) Text(stringResource(R.string.playlist_invalid), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.feed_cancel)) } },
        confirmButton = { TextButton({ result?.let(apply) }, enabled = result != null) { Text(stringResource(R.string.feed_apply)) } })
}
