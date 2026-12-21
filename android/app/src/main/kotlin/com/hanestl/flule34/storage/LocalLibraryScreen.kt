package com.hanestl.flule34.storage

import android.database.sqlite.SQLiteConstraintException
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.saveable.listSaver
import com.hanestl.flule34.feed.FeedTile
import com.hanestl.flule34.feed.PreviewDialog
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.CreateNewFolder
import com.hanestl.flule34.account.PlaylistFilter
import com.hanestl.flule34.account.PlaylistOrder
import com.hanestl.flule34.account.PlaylistLength
import com.hanestl.flule34.account.DurationBounds
import com.hanestl.flule34.account.DurationDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun LocalLibraryScreen(
    onVideo: (Video) -> Unit, opened: Long?, selectLibrary: (Long?) -> Unit,
    store: LocalStore = app().store,
    loadLibraries: suspend LocalStore.() -> List<LocalLibrary> = { libraries() },
    loadVideos: (suspend LocalStore.(Long) -> List<Video>)? = null,
) {
    val focusManager = LocalFocusManager.current
    val resourcesForImport = androidx.compose.ui.platform.LocalResources.current
    val context = LocalContext.current
    val app = context.applicationContext as HaruApp
    val libraryRevision by store.libraryRevision.collectAsState()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(LibraryOrder.MODIFIED) }
    var libraries by remember { mutableStateOf(emptyList<LocalLibrary>()) }
    var loading by remember(libraryRevision) { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<LocalLibrary?>(null) }
    var deleting by remember { mutableStateOf<LocalLibrary?>(null) }
    var clearing by remember { mutableStateOf<LocalLibrary?>(null) }
    val selected = libraries.firstOrNull { it.id == opened }
    val overviewState = rememberLazyListState()

    fun mutate(error: Int = R.string.storage_error, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) mutate(R.string.storage_bad_file) {
            val count = store.readBackup(app.contentResolver, uri)
            Toast.makeText(context, resourcesForImport.getString(R.string.storage_imported, count), Toast.LENGTH_SHORT).show()
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) mutate {
            store.writeBackup(app.contentResolver, uri, app.cacheDir)
            Toast.makeText(context, R.string.storage_exported, Toast.LENGTH_SHORT).show()
        }
    }
    BackHandler(opened != null) { selectLibrary(null) }
    LaunchedEffect(opened, refresh, libraryRevision) {
        loading = true
        failed = false
        try {
            libraries = store.loadLibraries()
            if (opened != null && libraries.none { it.id == opened }) selectLibrary(null)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (opened == null) {
            val visible = remember(libraries, query, order) {
                val matches = libraries.filter { it.name.contains(query.trim(), ignoreCase = true) }
                when (order) {
                    LibraryOrder.MODIFIED -> matches
                    LibraryOrder.CREATED -> matches.sortedByDescending { it.id }
                    LibraryOrder.NAME -> matches.sortedBy { it.name.lowercase() }
                }.sortedByDescending { it.isDefault }
            }
            if (loading && libraries.isEmpty()) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }
            TopLazyColumn(state = overviewState, contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 28.dp)) {
                item {
                    FilledTonalButton({ focusManager.clearFocus(); edit = LocalLibrary(0, "", 0) }, Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.CreateNewFolder, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.libscope_create))
                    }
                    LibrarySearch(query, { query = it }, order, { order = it }) {
                        Box {
                            IconButton({ focusManager.clearFocus(); menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.storage_menu)) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.storage_import_json)) }, onClick = {
                                    menu = false
                                    importer.launch(arrayOf("application/json", "text/plain"))
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.storage_export_json)) }, onClick = {
                                    menu = false
                                    exporter.launch("HaRu-libraries.json")
                                }, enabled = !loading && !failed && libraries.isNotEmpty())
                            }
                        }
                    }
                }
                when {
                    loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    failed -> item { Retry { refresh++ } }
                    visible.isEmpty() -> item {
                        if (query.isBlank()) ShelfEmpty(Icons.Outlined.VideoLibrary, R.string.storage_no_libraries,
                            R.string.storage_empty_hint)
                        else NoMatches(R.string.libscope_no_results) {
                            focusManager.clearFocus()
                            query = ""
                        }
                    }
                    else -> items(visible, key = { it.id }) { library ->
                        LibraryCard(library, { focusManager.clearFocus(); selectLibrary(library.id) },
                            { edit = library }, { deleting = library }, { clearing = library })
                    }
                }
            }
        } else {
            key(opened) {
                FolderContent(opened, selected, libraries, store, libraryRevision, refresh, loading, failed,
                    loadVideos, onVideo, back = { selectLibrary(null) }, retry = { refresh++ },
                    rename = { edit = it }, clear = { clearing = it }, delete = { deleting = it })
            }
        }
    }
    edit?.let { library ->
        NameDialog(library.name, { edit = null }) { name ->
            if (library.id == 0L) store.createLibrary(name) else store.renameLibrary(library.id, name)
        }
    }
    (clearing ?: deleting)?.let { target ->
        val clear = clearing != null
        val dismiss = { clearing = null; deleting = null }
        AlertDialog(onDismissRequest = dismiss, title = {
            Text(stringResource(if (clear) R.string.folder_clear_confirm else R.string.storage_confirm, target.name))
        }, text = {
            Text(stringResource(if (clear) R.string.folder_clear_hint else R.string.storage_delete_hint))
        }, confirmButton = {
            TextButton({
                dismiss()
                mutate {
                    if (clear) store.clearFolder(target.id) else {
                        store.deleteLibrary(target.id)
                        if (opened == target.id) selectLibrary(null)
                    }
                }
            }) { Text(stringResource(if (clear) R.string.folder_clear else R.string.storage_delete)) }
        }, dismissButton = {
            TextButton(dismiss) { Text(stringResource(R.string.storage_cancel)) }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalLibraryHeader(
    title: String, filter: PlaylistFilter, back: () -> Unit,
    site: Site? = null, onSite: ((Site?) -> Unit)? = null,
    searchable: Boolean = true,
    tools: @Composable () -> Unit = {}, play: (@Composable () -> Unit)? = null,
    update: (PlaylistFilter) -> Unit,
) {
    val focus = LocalFocusManager.current
    var show by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.storage_back)) }
        }
        Text(title, Modifier.weight(1f).padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (searchable) IconButton({ focus.clearFocus(); show = true }) {
            val count = filter.activeCount + if (site == null) 0 else 1
            BadgedBox(badge = {
                if (count > 0) Badge { Text(count.toString()) }
            }) { Icon(Icons.Default.Tune, stringResource(R.string.feed_filter)) }
        }
        tools()
    }
    if (searchable) ShelfSearchRow {
        LibrarySearchField(filter.query, R.string.libscope_search_library, Modifier.weight(1f),
            clearLabel = R.string.feed_clear) { update(filter.copy(query = it)) }
        play?.invoke()
    }
    if (show) LibraryVideoFiltersSheet(filter, R.string.storage_filter_title, stringResource(R.string.storage_recent),
        fullOptions = true, site = site, onSite = onSite, dismiss = { show = false }, update = update)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryVideoFiltersSheet(
    filter: PlaylistFilter, title: Int, sourceLabel: String, fullOptions: Boolean, history: Boolean = false,
    site: Site? = null, onSite: ((Site?) -> Unit)? = null,
    dismiss: () -> Unit, update: (PlaylistFilter) -> Unit,
) {
    var draft by rememberSaveable(stateSaver = libraryFilterSaver) { mutableStateOf(filter) }
    var custom by rememberSaveable { mutableStateOf(false) }
    var draftSite by rememberSaveable { mutableStateOf(site) }
    ModalBottomSheet(onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp, 8.dp, 20.dp, 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(title), Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.titleLarge)
            @Composable fun field(label: Int, options: Map<String, String>, value: String, select: (String) -> Unit) {
                Column {
                    Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(4.dp))
                    OutlinedChoice(label, options, value, select)
                }
            }
            val sorts = if (fullOptions) listOf(PlaylistOrder.SOURCE, PlaylistOrder.NEWEST, PlaylistOrder.VIEWS, PlaylistOrder.OLDEST,
                PlaylistOrder.TITLE, PlaylistOrder.RATING, PlaylistOrder.VOTES, PlaylistOrder.LONGEST)
            else buildList {
                add(PlaylistOrder.SOURCE)
                if (history) {
                    add(PlaylistOrder.VIEWS)
                    add(PlaylistOrder.OLDEST)
                } else add(PlaylistOrder.NEWEST)
                add(PlaylistOrder.TITLE)
                add(PlaylistOrder.RATING)
                add(PlaylistOrder.LONGEST)
            }
            field(R.string.feed_sort, sorts.associate { order ->
                val label = if (order == PlaylistOrder.SOURCE) sourceLabel else stringResource(order.sortLabel(history))
                // Local folders already own the entire dataset. Account shelves only sort
                // downloaded rows unless a specific server order is requested.
                order.name to if (onSite == null && order.sortsLoadedRows(history)) {
                    stringResource(R.string.shelf_loaded_order, label)
                } else label
            }, draft.order.name) {
                draft = draft.copy(order = PlaylistOrder.valueOf(it))
            }
            val bounds = draft.custom
            val customLabel = stringResource(R.string.playlist_custom) +
                if (bounds.active) " · ${bounds.min ?: 0} – ${bounds.max ?: "∞"}" else ""
            val durations = PlaylistLength.entries.associate { it.name to stringResource(it.label) } +
                if (fullOptions) mapOf("custom" to customLabel) else emptyMap()
            field(R.string.storage_duration, durations, if (bounds.active) "custom" else draft.length.name) {
                if (it == "custom") custom = true
                else draft = draft.copy(length = PlaylistLength.valueOf(it), custom = DurationBounds(null, null))
            }
            if (fullOptions && bounds.active) TextButton({ custom = true }) { Text(stringResource(R.string.playlist_custom)) }
            val any = stringResource(R.string.feed_all)
            if (onSite != null) {
                val sites = mapOf("" to any) + Site.entries.associate { it.name to it.label }
                field(R.string.folder_site, sites, draftSite?.name.orEmpty()) { value ->
                    draftSite = Site.entries.find { it.name == value }
                }
            }
            field(R.string.feed_rating, listOf(0, 70, 80, 90, 95).associate {
                it.toString() to if (it == 0) any else "$it%"
            }, draft.minRating.toString()) { draft = draft.copy(minRating = it.toInt()) }
            if (fullOptions) field(R.string.feed_votes, listOf(0, 5, 10, 25, 50, 100).associate {
                it.toString() to if (it == 0) any else stringResource(R.string.storage_votes, it)
            }, draft.minVotes.toString()) { draft = draft.copy(minVotes = it.toInt()) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton({ draft = draft.resetFilters(); draftSite = null }) { Text(stringResource(R.string.feed_reset)) }
                Button({ onSite?.invoke(draftSite); update(draft); dismiss() }) { Text(stringResource(R.string.feed_apply)) }
            }
        }
    }
    if (custom) DurationDialog(draft.custom, { custom = false }) { bounds ->
        draft = draft.copy(length = PlaylistLength.ANY, custom = bounds)
        custom = false
    }
}

internal val libraryFilterSaver = listSaver<PlaylistFilter, Any>(
    save = { listOf(it.query, it.order.name, it.length.name, it.minRating, it.minVotes,
        it.custom.min ?: -1, it.custom.max ?: -1) },
    restore = { values ->
        PlaylistFilter(values[0] as String, PlaylistOrder.valueOf(values[1] as String),
            PlaylistLength.valueOf(values[2] as String), values[3] as Int, values[4] as Int,
            DurationBounds((values[5] as Int).takeIf { it >= 0 }, (values[6] as Int).takeIf { it >= 0 }))
    },
)

private enum class LibraryOrder(val label: Int) {
    MODIFIED(R.string.libscope_modified), CREATED(R.string.libscope_created), NAME(R.string.libscope_name),
}

@Composable
private fun LibrarySearch(query: String, update: (String) -> Unit, order: LibraryOrder, sort: (LibraryOrder) -> Unit,
                          more: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    var expanded by remember { mutableStateOf(false) }
    ShelfSearchRow(inset = false) {
        LibrarySearchField(query, R.string.libscope_search, Modifier.weight(1f),
            clearLabel = R.string.feed_clear, update = update)
        Box {
            IconButton({ focus.clearFocus(); expanded = true }) {
                Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.feed_sort))
            }
            DropdownMenu(expanded, { expanded = false }) {
                LibraryOrder.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(stringResource(option.label)) },
                        leadingIcon = { RadioButton(option == order, null) },
                        onClick = { sort(option); expanded = false })
                }
            }
        }
        more()
    }
}

@Composable
private fun LibraryCard(library: LocalLibrary, open: () -> Unit, rename: () -> Unit, delete: () -> Unit, clear: () -> Unit) {
    val focus = LocalFocusManager.current
    var expanded by remember { mutableStateOf(false) }
    Card(onClick = open, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(if (library.isDefault) Icons.Default.Favorite else Icons.Outlined.VideoLibrary, null)
            Text(library.name, Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 6.dp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(library.count.toString(), style = MaterialTheme.typography.labelLarge)
            Box {
                IconButton({ focus.clearFocus(); expanded = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.libscope_more_actions)) }
                DropdownMenu(expanded, { expanded = false }) {
                    if (!library.isDefault) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.storage_rename)) }, onClick = { expanded = false; rename() })
                        DropdownMenuItem(text = { Text(stringResource(R.string.storage_delete)) }, onClick = { expanded = false; delete() })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.folder_clear)) }, enabled = library.count > 0,
                        onClick = { expanded = false; clear() })
                }
            }
        }
    }
}

@Composable
internal fun LocalVideoGrid(
    videos: List<Video>, columns: Int, hidden: Boolean, preview: Boolean,
    onVideo: (Video) -> Unit, state: LazyStaggeredGridState = rememberLazyStaggeredGridState(),
    footer: (@Composable () -> Unit)? = null, checkCovers: Boolean = false, remove: (Video) -> Unit,
) {
    var target by remember { mutableStateOf<Video?>(null) }
    VideoMasonry(videos, columns, state = state, bottom = 48.dp, footer = footer) { video, compact ->
        FeedTile(video, hidden, preview, open = { onVideo(video) }, showPreview = { target = video },
            compact = compact, onVideo = onVideo, removeFromLibrary = { remove(video) },
            folderGrid = if (checkCovers) state else null)
    }
    target?.let { video ->
        PreviewDialog(app(), video, { target = null }) { target = null; onVideo(video) }
    }
}

@Composable
internal fun NameDialog(original: String, dismiss: () -> Unit, hint: Int? = null, save: suspend (String) -> Unit) {
    var name by rememberSaveable(original) { mutableStateOf(original) }
    var error by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val characters = remember { android.icu.text.BreakIterator.getCharacterInstance() }
    val count = remember(name) {
        characters.setText(name)
        characters.first()
        var length = 0
        while (characters.next() != android.icu.text.BreakIterator.DONE) length++
        length
    }
    val valid = name.isNotBlank() && count <= 40
    fun submit() {
        if (busy || !valid) return
        val value = name.trim()
        busy = true
        scope.launch {
            try {
                save(value)
                dismiss()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SQLiteConstraintException) {
                error = R.string.storage_duplicate
            } catch (_: Exception) {
                error = R.string.storage_error
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) dismiss() },
        title = { Text(stringResource(if (original.isBlank()) R.string.libscope_create else R.string.storage_rename_title)) },
        text = {
            OutlinedTextField(name, { input ->
                characters.setText(input)
                val limit = characters.next(40)
                name = if (limit == android.icu.text.BreakIterator.DONE || count > 40 && input.length < name.length) input
                    else input.substring(0, limit)
                error = 0
            }, modifier = Modifier.focusRequester(focus), singleLine = true, enabled = !busy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                label = { Text(stringResource(R.string.storage_name)) }, isError = error != 0 || count > 40,
                placeholder = { if (hint != null) Text(stringResource(hint)) },
                supportingText = {
                    Row(Modifier.fillMaxWidth()) {
                        if (error != 0) Text(stringResource(error), Modifier.weight(1f))
                        else Spacer(Modifier.weight(1f))
                        Text("$count/40")
                    }
                })
            LaunchedEffect(focus) { focus.requestFocus() }
        }, confirmButton = {
            Button(enabled = !busy && valid, onClick = ::submit) { Text(stringResource(R.string.storage_save)) }
        }, dismissButton = {
            TextButton(dismiss, enabled = !busy) { Text(stringResource(R.string.storage_cancel)) }
        })
}
