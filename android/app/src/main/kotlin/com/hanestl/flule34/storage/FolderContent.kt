package com.hanestl.flule34.storage

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.account.LocalQueueHost
import com.hanestl.flule34.account.PlaylistFilter
import com.hanestl.flule34.translate.rememberTranslationQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun FolderContent(
    id: Long, folder: LocalLibrary?, folders: List<LocalLibrary>, store: LocalStore,
    revision: Long, refresh: Int, loading: Boolean, failed: Boolean,
    loadVideos: (suspend LocalStore.(Long) -> List<Video>)?, onVideo: (Video) -> Unit,
    back: () -> Unit, retry: () -> Unit,
    rename: (LocalLibrary) -> Unit, clear: (LocalLibrary) -> Unit, delete: (LocalLibrary) -> Unit,
) {
    val context = LocalContext.current
    val prefs = app().prefs
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var filter by rememberSaveable(stateSaver = libraryFilterSaver) { mutableStateOf(PlaylistFilter()) }
    var site by rememberSaveable { mutableStateOf<Site?>(null) }
    val filtered = filter.active || filter.query.isNotEmpty() || site != null
    val translations = rememberTranslationQuery(filter.query)
    val grid = key(filter, site) { rememberLazyStaggeredGridState() }
    val source = remember(id, refresh, revision, site) { LocalVideoSource(store, id, loadVideos, site) }
    val pages = remember(source, filter, translations) { LocalPages<Video>() }
    val columns = LayoutColumns.VIDEO.read(prefs)
    var checking by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateMapOf<String, Video>() }
    var busy by remember { mutableStateOf(false) }
    fun leave() {
        chosen.clear()
        managing = false
    }
    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, R.string.storage_error, Toast.LENGTH_SHORT).show()
            } finally { busy = false }
        }
    }
    BackHandler(managing || busy) { if (!busy) leave() }
    if (checking) {
        // Checking covers the entire folder, not just the current filter or page.
        InvalidFolderManagement(id, store, { loadVideos?.invoke(store, id) ?: store.videos(id) }) { checking = false }
    }
    LocalQueueHost(load = { source.all(filter, translations) }) { play ->
        if (managing) {
            FolderBatchBar(id, folders, store, chosen, busy, ::leave,
                selectAll = { perform { chosen.putAll(source.all(filter, translations).associateBy { it.storageId }) } },
                apply = { write -> perform { write(); leave() } })
        } else {
            val ready = !loading && !failed && !busy && pages.rows.isNotEmpty()
            LocalLibraryHeader(folder?.name.orEmpty(), filter, back, site, { site = it },
                searchable = filtered || (folder?.count ?: 0) > 0, tools = {
                if (folder != null && (folder.count > 0 || !folder.isDefault)) {
                    ShelfManagement(enabled = !loading && !failed && !busy) { close ->
                        if (folder.count > 0) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.folder_manage)) }, enabled = ready,
                                onClick = { close(); managing = true })
                            DropdownMenuItem(text = { Text(stringResource(R.string.invalid_manage)) },
                                onClick = { close(); checking = true })
                            HorizontalDivider()
                        }
                        if (!folder.isDefault) DropdownMenuItem(text = { Text(stringResource(R.string.storage_rename)) },
                            onClick = { close(); rename(folder) })
                        if (folder.count > 0) DropdownMenuItem(text = { Text(stringResource(R.string.folder_clear)) },
                            onClick = { close(); clear(folder) })
                        if (!folder.isDefault) DropdownMenuItem(text = { Text(stringResource(R.string.storage_delete)) },
                            onClick = { close(); delete(folder) })
                    }
                }
            }, play = {
                FilledTonalButton({ focus.clearFocus(); play(null) }, enabled = ready,
                    contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.local_queue_play_all))
                }
            }) { filter = it }
        }
        if (loading || failed || folder == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (failed) Retry(retry) else CircularProgressIndicator()
            }
        } else {
            pages.Content({ grid.firstVisibleItemIndex }, { it.storageId },
                load = { limit, offset, _ -> source.page(filter, limit, offset, translations) },
                empty = {
                    if (filtered) NoMatches(R.string.storage_library_no_match) {
                        focus.clearFocus()
                        filter = PlaylistFilter()
                        site = null
                    } else ShelfEmpty(Icons.Outlined.FavoriteBorder, R.string.storage_library_empty, R.string.empty_folder_hint)
                }) { rows, footer ->
                if (managing) {
                    FolderSelectionGrid(rows, columns, grid, chosen, busy, footer)
                } else {
                    LocalVideoGrid(rows, columns, prefs.getBoolean("blurThumbnails", false),
                        prefs.getBoolean("preview", true), onVideo, state = grid, footer = footer,
                        checkCovers = loadVideos == null && store === app().store) { video ->
                        perform { store.removeFromLibrary(id, video) }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderSelectionGrid(
    videos: List<Video>, columns: Int, grid: LazyStaggeredGridState, chosen: MutableMap<String, Video>,
    busy: Boolean, footer: (@Composable () -> Unit)?,
) {
    VideoMasonry(videos, columns, state = grid, bottom = 48.dp, footer = footer) { video, compact ->
        val selected = video.storageId in chosen
        Column(Modifier.toggleable(selected, enabled = !busy, role = Role.Checkbox) { checked ->
            if (checked) chosen[video.storageId] = video else chosen.remove(video.storageId)
        }) {
            Cover(video, Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                Checkbox(selected, onCheckedChange = null, enabled = !busy)
                Text(video.title, Modifier.padding(start = 8.dp), maxLines = if (compact) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

private enum class FolderBatch { ADD, MOVE, REMOVE }

@Composable
private fun FolderBatchBar(
    id: Long, folders: List<LocalLibrary>, store: LocalStore, selected: MutableMap<String, Video>,
    busy: Boolean, close: () -> Unit, selectAll: () -> Unit, apply: (suspend () -> Unit) -> Unit,
) {
    var operation by remember { mutableStateOf<FolderBatch?>(null) }
    val enabled = selected.isNotEmpty() && !busy
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(close, enabled = !busy) { Icon(Icons.Default.Close, stringResource(R.string.storage_cancel)) }
        Text(stringResource(R.string.feed_selected_count, selected.size), Modifier.weight(1f))
        TextButton(selectAll, enabled = !busy) { Text(stringResource(R.string.folder_all_results)) }
        IconButton({ selected.clear() }, enabled = enabled) {
            Icon(Icons.Default.Deselect, stringResource(R.string.folder_deselect))
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        TextButton({ operation = FolderBatch.ADD }, Modifier.weight(1f), enabled = enabled) {
            Text(stringResource(R.string.folder_copy))
        }
        TextButton({ operation = FolderBatch.MOVE }, Modifier.weight(1f), enabled = enabled && folders.any { it.id != id }) {
            Text(stringResource(R.string.folder_move))
        }
        TextButton({ operation = FolderBatch.REMOVE }, Modifier.weight(1f), enabled = enabled) {
            Text(stringResource(R.string.storage_remove),
                color = if (enabled) MaterialTheme.colorScheme.error else LocalContentColor.current)
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    operation?.let { action ->
        val videos = remember(action) { selected.values.toList() }
        val dismiss = { operation = null }
        when (action) {
            FolderBatch.ADD -> AddToFolders(videos, store, excludeId = id) { saved ->
                dismiss()
                if (saved) close()
            }
            FolderBatch.MOVE -> AlertDialog(onDismissRequest = dismiss,
                title = { Text(stringResource(R.string.folder_move_count, videos.size)) },
                text = {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(folders.filterNot { it.id == id }, key = { it.id }) { target ->
                            TextButton({
                                dismiss()
                                apply { store.transferToFolder(id, target.id, videos, move = true) }
                            }, modifier = Modifier.fillMaxWidth()) { Text(target.name) }
                        }
                    }
                }, confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.storage_cancel)) } })
            FolderBatch.REMOVE -> AlertDialog(onDismissRequest = dismiss,
                title = { Text(stringResource(R.string.folder_remove_count, videos.size)) },
                text = { Text(stringResource(R.string.folder_clear_hint)) },
                confirmButton = {
                    TextButton({ dismiss(); apply { store.removeFromFolder(id, videos) } }) {
                        Text(stringResource(R.string.storage_remove))
                    }
                }, dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.storage_cancel)) } })
        }
    }
}
