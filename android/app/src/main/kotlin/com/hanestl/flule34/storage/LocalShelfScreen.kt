package com.hanestl.flule34.storage

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.BrandMark
import com.hanestl.flule34.Cover
import com.hanestl.flule34.LibrarySearchField
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.TopLazyColumn
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.LocalQueueHost
import com.hanestl.flule34.app
import com.hanestl.flule34.feed.VideoActions
import com.hanestl.flule34.translate.TranslatedText
import com.hanestl.flule34.translate.TranslationQuery
import com.hanestl.flule34.translate.rememberTranslationQuery
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface Removal {
    data object Clear : Removal
    data object Finished : Removal
    data class Items(val videos: List<Video>) : Removal
}

private data class ShelfFilter(val query: String, val site: Site?, val watch: WatchFilter) {
    val unfiltered get() = query.isEmpty() && site == null && watch == WatchFilter.ALL

    suspend fun load(store: LocalStore, shelf: LocalShelf, translations: TranslationQuery, limit: Int, offset: Int) =
        store.searchLocalVideos(shelf, translations, site, limit, offset, watch)
}

@Composable
internal fun LocalShelfScreen(
    shelf: LocalShelf, onVideo: (Video) -> Unit, store: LocalStore = app().store, active: Boolean = true,
) = key(shelf) {
    var query by rememberSaveable { mutableStateOf("") }
    var site by rememberSaveable { mutableStateOf<Site?>(null) }
    var watch by rememberSaveable { mutableStateOf(WatchFilter.ALL) }
    val filter = ShelfFilter(query.trim(), site, watch)
    val translations = rememberTranslationQuery(filter.query)
    val content: @Composable (((Video?) -> Unit)?) -> Unit = { play ->
        ShelfContent(shelf, store, onVideo, active, query, filter, translations, play,
            setQuery = { query = it }, setSite = { site = it }, setWatch = { watch = it })
    }
    if (shelf == LocalShelf.LATER) {
        // Never build a queue from the visible page alone. Freeze this search and order at launch.
        LocalQueueHost(load = { filter.load(store, shelf, translations, Int.MAX_VALUE, 0).map { it.video } }) { play ->
            content(play)
        }
    } else {
        content(null)
    }
}

@Composable
private fun ShelfContent(
    shelf: LocalShelf, store: LocalStore, onVideo: (Video) -> Unit, active: Boolean,
    query: String, filter: ShelfFilter, translations: TranslationQuery, play: ((Video?) -> Unit)?,
    setQuery: (String) -> Unit, setSite: (Site?) -> Unit, setWatch: (WatchFilter) -> Unit,
) {
    val browsing = shelf == LocalShelf.BROWSE
    val context = LocalContext.current
    val prefs = app().prefs
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val changes = remember(store, shelf) { store.shelfRevision(shelf) }
    // Offscreen pager siblings only need the latest committed state when they become active.
    var revision by remember(changes) { mutableLongStateOf(changes.value) }
    LaunchedEffect(changes, active) {
        if (active) changes.collect { revision = it }
    }
    val pages = remember(revision, filter, translations) { LocalPages<LocalEntry>() }
    // Keep the editor through page reloads, e.g. when backspacing the last letter.
    var hasRecords by remember(revision) { mutableStateOf(false) }
    if (!hasRecords && pages.rows.isNotEmpty()) SideEffect { hasRecords = true }
    val filtered = !filter.unfiltered || query.isNotEmpty()
    val state = key(filter) { rememberLazyListState() }
    val selected = remember(filter) { mutableStateMapOf<String, Video>() }
    var selecting by remember(filter) { mutableStateOf(false) }
    var pending by remember(filter) { mutableStateOf<Removal?>(null) }
    var menu by remember(filter) { mutableStateOf<LocalEntry?>(null) }
    var adding by remember(filter) { mutableStateOf<List<Video>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val title = stringResource(if (browsing) R.string.local_shelf_browse else R.string.local_shelf_later)
    fun leaveSelection() {
        selecting = false
        selected.clear()
    }
    fun toggle(video: Video) {
        if (selected.remove(video.storageId) == null) selected[video.storageId] = video
    }
    fun mutate(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
                leaveSelection()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                Toast.makeText(context, R.string.storage_error, Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }
    fun mark(videos: List<Video>, completed: Boolean) {
        fun allowed() = !completed || (prefs.getBoolean("rememberPlaybackProgress", true) &&
            !prefs.getBoolean(PRIVATE_MODE, false))
        if (!allowed()) {
            Toast.makeText(context, R.string.local_shelf_mark_private, Toast.LENGTH_LONG).show()
            return
        }
        mutate { store.markCompleted(videos, completed) { allowed() } }
    }
    BackHandler(active && selecting) { if (!busy) leaveSelection() }
    Column(Modifier.fillMaxSize()) {
        if (selecting) {
            SelectionBar(selected.size, !busy, !browsing, ::leaveSelection,
                add = { adding = selected.values.toList() },
                mark = { mark(selected.values.toList(), it) },
                remove = { pending = Removal.Items(selected.values.toList()) })
        } else if (filtered || hasRecords || pages.rows.isNotEmpty()) {
            val available = !busy && pages.rows.isNotEmpty()
            ShelfSearchRow {
                LibrarySearchField(query, R.string.local_shelf_search, Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }), update = setQuery)
                ShelfManagement(available) { close ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.local_shelf_select)) },
                        onClick = { close(); selecting = true })
                    if (!browsing && filter.query.isEmpty() && filter.site == null && filter.watch != WatchFilter.UNFINISHED) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.local_shelf_clear_finished)) },
                            onClick = { close(); pending = Removal.Finished })
                    }
                    if (filter.unfiltered) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.local_shelf_clear),
                            color = MaterialTheme.colorScheme.error) }, onClick = { close(); pending = Removal.Clear })
                    }
                }
            }
            ShelfFilters(filter, browsing, setSite, setWatch, available) {
                focus.clearFocus()
                play?.invoke(null)
            }
        }
        val locale = LocalConfiguration.current.locales[0]
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val date = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
        val time = remember(locale) { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale) }
        pages.Content({ state.firstVisibleItemIndex }, { it.video.storageId },
            load = { limit, offset, _ -> filter.load(store, shelf, translations, limit, offset) },
            empty = {
                when {
                    filtered -> NoMatches(R.string.libscope_filtered_empty) {
                        focus.clearFocus()
                        setQuery("")
                        setSite(null)
                        setWatch(WatchFilter.ALL)
                    }
                    browsing -> EmptyHistory(prefs)
                    else -> ShelfEmpty(Icons.Default.Schedule, R.string.empty_later_title, R.string.local_shelf_empty_later)
                }
            }) { rows, footer ->
            TopLazyColumn(state = state, contentPadding = PaddingValues(bottom = 32.dp)) {
                itemsIndexed(rows, key = { _, entry -> entry.video.storageId }) { index, entry ->
                    val stamp = Instant.ofEpochSecond(entry.updatedAt).atZone(zone)
                    val day = stamp.toLocalDate()
                    // Keep the heading in the first row so list indices and paging offsets agree.
                    if (shelf == LocalShelf.BROWSE && (index == 0 ||
                        day != Instant.ofEpochSecond(rows[index - 1].updatedAt).atZone(zone).toLocalDate())) {
                        val label = when (day) {
                            today -> stringResource(R.string.local_shelf_today)
                            today.minusDays(1) -> stringResource(R.string.local_shelf_yesterday)
                            else -> day.format(date)
                        }
                        Text(label, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    val video = entry.video
                    ShelfRow(entry, browsing, if (browsing) stamp.format(time) else day.format(date),
                        checked = if (selecting) selected.containsKey(video.storageId) else null,
                        activate = { if (selecting) toggle(video) else onVideo(video) },
                        action = {
                            if (!busy) {
                                if (browsing) pending = Removal.Items(listOf(video)) else menu = entry
                            }
                        })
                }
                if (footer != null) item { footer() }
            }
        }
    }
    adding?.let { videos ->
        AddToFolders(videos, store) { saved ->
            adding = null
            if (saved) leaveSelection()
        }
    }
    menu?.let { entry ->
        val label = if (entry.completed) R.string.local_shelf_unmark else R.string.local_shelf_mark
        VideoActions(entry.video, onVideo, store = store, removeLabel = R.string.device_later_remove,
            removeFromLibrary = { pending = Removal.Items(listOf(entry.video)) },
            localAction = label to { mark(listOf(entry.video), !entry.completed) }) { menu = null }
    }
    pending?.let { action ->
        val dismiss = { pending = null }
        AlertDialog(onDismissRequest = dismiss, title = {
            val prompt = when (action) {
                Removal.Clear -> stringResource(R.string.local_shelf_clear_title, title)
                Removal.Finished -> stringResource(R.string.local_shelf_clear_finished_title)
                is Removal.Items -> if (action.videos.size == 1) {
                    stringResource(R.string.local_shelf_remove_title, action.videos.single().title, title)
                } else stringResource(R.string.local_shelf_batch_title, action.videos.size, title)
            }
            Text(prompt, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }, text = {
            Text(stringResource(if (browsing) R.string.local_shelf_history_remove_hint else R.string.local_shelf_remove_hint))
        }, confirmButton = {
            TextButton(onClick = {
                if (busy || pending !== action) return@TextButton
                dismiss()
                mutate {
                    when (action) {
                        Removal.Clear -> store.clearLocal(shelf)
                        Removal.Finished -> store.clearCompletedLater()
                        is Removal.Items -> store.removeLocal(shelf, action.videos)
                    }
                }
            }) { Text(stringResource(if (action is Removal.Items) R.string.storage_remove else R.string.local_shelf_clear)) }
        }, dismissButton = {
            TextButton(dismiss) { Text(stringResource(R.string.storage_cancel)) }
        })
    }
}

@Composable
private fun SelectionBar(
    count: Int, enabled: Boolean, later: Boolean, close: () -> Unit, add: () -> Unit,
    mark: (Boolean) -> Unit, remove: () -> Unit,
) {
    val available = count > 0 && enabled
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(close, enabled = enabled) { Icon(Icons.Default.Close, stringResource(R.string.storage_cancel)) }
        Text(stringResource(R.string.local_shelf_selected, count), Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val addLabel = stringResource(R.string.device_add_folders)
        TextButton(add, Modifier.weight(1f).semantics { contentDescription = addLabel }, enabled = available) {
            Text(stringResource(R.string.device_favorite))
        }
        if (later) {
            var opened by remember { mutableStateOf(false) }
            val watchLabel = stringResource(R.string.local_shelf_mark_options)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TextButton({ opened = true }, Modifier.fillMaxWidth().semantics { contentDescription = watchLabel }, enabled = available) {
                    Text(stringResource(R.string.shelves_mark))
                    Icon(Icons.Default.ArrowDropDown, null, Modifier.size(16.dp))
                }
                DropdownMenu(opened, { opened = false }) {
                    for (finished in listOf(true, false)) {
                        val label = if (finished) R.string.local_shelf_mark else R.string.local_shelf_unmark
                        DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                            opened = false
                            if (available) mark(finished)
                        })
                    }
                }
            }
        }
        val removeLabel = stringResource(R.string.storage_remove)
        TextButton(remove, Modifier.weight(1f).semantics { contentDescription = removeLabel }, enabled = available) {
            Text(removeLabel, color = if (available) MaterialTheme.colorScheme.error else LocalContentColor.current)
        }
    }
}

private val WatchFilter.label: Int get() = when (this) {
    WatchFilter.ALL -> R.string.local_shelf_any
    WatchFilter.IN_PROGRESS -> R.string.storage_history
    WatchFilter.BROWSED -> R.string.local_shelf_browsed
    WatchFilter.COMPLETED -> R.string.local_shelf_completed
    WatchFilter.UNFINISHED -> R.string.local_shelf_unfinished
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShelfFilters(
    filter: ShelfFilter, browsing: Boolean, setSite: (Site?) -> Unit, setWatch: (WatchFilter) -> Unit,
    available: Boolean, playAll: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val filters = if (browsing) {
        listOf(WatchFilter.ALL, WatchFilter.IN_PROGRESS, WatchFilter.COMPLETED, WatchFilter.BROWSED)
    } else listOf(WatchFilter.ALL, WatchFilter.UNFINISHED, WatchFilter.COMPLETED)
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        var sites by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf(false) }
        Box {
            FilterChip(selected = filter.site != null, onClick = { focus.clearFocus(); sites = true },
                label = { Text(filter.site?.label ?: stringResource(R.string.local_shelf_all)) },
                trailingIcon = { Icon(Icons.Default.ArrowDropDown, stringResource(R.string.shelves_source), Modifier.size(16.dp)) })
            DropdownMenu(sites, { sites = false }) {
                for (option in listOf(null, Site.R34, Site.HANIME)) {
                    DropdownMenuItem(text = { Text(option?.label ?: stringResource(R.string.local_shelf_all)) },
                        leadingIcon = { RadioButton(filter.site == option, null) },
                        onClick = { sites = false; setSite(option) })
                }
            }
        }
        Box {
            FilterChip(selected = filter.watch != WatchFilter.ALL, onClick = { focus.clearFocus(); status = true },
                label = { Text(stringResource(filter.watch.label)) },
                trailingIcon = { Icon(Icons.Default.ArrowDropDown, stringResource(R.string.shelves_status), Modifier.size(16.dp)) })
            DropdownMenu(status, { status = false }) {
                for (watch in filters) {
                    DropdownMenuItem(text = { Text(stringResource(watch.label)) },
                        leadingIcon = { RadioButton(filter.watch == watch, null) },
                        onClick = { status = false; setWatch(watch) })
                }
            }
        }
        if (!browsing) {
            FilledTonalButton(playAll, enabled = available, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.local_queue_play_all))
            }
        }
    }
}

@Composable
private fun ShelfRow(
    entry: LocalEntry, browsing: Boolean, timestamp: String, checked: Boolean?, activate: () -> Unit, action: () -> Unit,
) {
    val video = entry.video
    val progress = when {
        entry.completed -> 1f
        entry.positionMs > 0 && entry.durationMs > 0 -> (entry.positionMs.toFloat() / entry.durationMs).coerceIn(0f, 1f)
        else -> 0f
    }
    val watched = when {
        entry.completed -> stringResource(R.string.local_shelf_completed)
        progress > 0 -> stringResource(R.string.local_shelf_progress, (progress * 100).toInt().coerceIn(1, 99))
        entry.played -> stringResource(R.string.local_shelf_unfinished)
        browsing -> stringResource(R.string.local_shelf_browsed)
        else -> stringResource(R.string.local_shelf_unplayed)
    }
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val status = if (checked == null) Modifier else Modifier.semantics { selected = checked }
        Row(Modifier.weight(1f).then(status).clickable(onClick = activate).padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.widthIn(max = 540.dp).fillMaxWidth(.38f)) {
                Cover(video, Modifier.fillMaxWidth())
                if (progress > 0f) LinearProgressIndicator(progress = { progress },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                if (!browsing && checked == null) {
                    FilledTonalIconButton(action, Modifier.align(Alignment.TopEnd).size(36.dp)) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.libscope_more_actions), Modifier.size(18.dp))
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TranslatedText(video.title, maxLines = 2, video = video, onClick = activate)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BrandMark(video.site, size = 16)
                    Text(timestamp, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(watched, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (checked != null) {
            Checkbox(checked, onCheckedChange = { activate() })
        } else if (browsing) {
            IconButton(action) { Icon(Icons.Default.Close, stringResource(R.string.storage_remove)) }
        }
    }
}
