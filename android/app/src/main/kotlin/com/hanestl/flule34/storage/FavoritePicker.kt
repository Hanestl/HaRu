package com.hanestl.flule34.storage

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.R
import com.hanestl.flule34.Video
import com.hanestl.flule34.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Editing a folder name is independent of committing this video’s pending selection.
internal data class FolderSelection(val original: Set<Long>, val selected: Set<Long>) {
    val added get() = selected - original
    val removed get() = original - selected
    fun toggle(id: Long) = copy(selected = if (id in selected) selected - id else selected + id)
}

internal fun initialSelection(folders: List<LocalLibrary>, original: Set<Long>): FolderSelection {
    val selected = original.ifEmpty { folders.filter { it.isDefault }.mapTo(mutableSetOf()) { it.id } }
    return FolderSelection(original, selected)
}

@Composable
fun LibraryPicker(video: Video, store: LocalStore = app().store, onDismiss: () -> Unit) {
    key(store, video.storageId) {
        LibrarySelection(onDismiss, load = { store.libraries() to store.libraryIds(video) },
            create = store::createLibrary, rename = store::renameLibrary) { selection ->
            if (selection.added.isNotEmpty() || selection.removed.isNotEmpty()) {
                store.updateMembership(video, selection.added, selection.removed)
            }
        }
    }
}

@Composable
internal fun AddToFolders(
    videos: List<Video>, store: LocalStore = app().store, excludeId: Long? = null,
    onDismiss: (saved: Boolean) -> Unit,
) {
    key(store, excludeId, videos.map { it.storageId }) {
        var added by remember { mutableStateOf(false) }
        LibrarySelection({ onDismiss(added) },
            load = { store.libraries().filterNot { it.id == excludeId } to emptySet() },
            create = store::createLibrary, rename = store::renameLibrary, addOnly = true) { selection ->
            store.addToFolders(selection.added, videos)
            added = true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibrarySelection(
    dismiss: () -> Unit, load: suspend () -> Pair<List<LocalLibrary>, Set<Long>>,
    create: suspend (String) -> Long, rename: suspend (Long, String) -> Unit,
    addOnly: Boolean = false, save: suspend (FolderSelection) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var folders by remember { mutableStateOf<List<LocalLibrary>?>(null) }
    var draft by remember { mutableStateOf<FolderSelection?>(null) }
    var filter by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<LocalLibrary?>(null) }
    var creating by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        failed = false
        try {
            val (rows, ids) = load()
            folders = rows
            draft = initialSelection(rows, ids)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { failed = true }
    }
    val current = draft
    fun finish() {
        if (saving || current == null || (addOnly && current.selected.isEmpty())) return
        saving = true
        failed = false
        scope.launch {
            try {
                save(current)
                dismiss()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) { failed = true } finally { saving = false }
        }
    }
    ModalBottomSheet(onDismissRequest = { if (!saving) dismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = {
            it != SheetValue.Hidden || !saving
        })) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.device_add_folders), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { creating = true }, enabled = !saving && current != null) {
                    Icon(Icons.Default.CreateNewFolder, stringResource(R.string.libscope_create))
                }
            }
            if (failed) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.storage_error), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                TextButton({ if (current == null) attempt++ else finish() }) { Text(stringResource(R.string.account_retry)) }
            }
            if (saving || current == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (current != null) {
                OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), enabled = !saving, singleLine = true,
                    placeholder = { Text(stringResource(R.string.libscope_search)) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { if (filter.isNotEmpty()) IconButton({ filter = "" }) {
                        Icon(Icons.Default.Clear, stringResource(R.string.account_close))
                    } })
                val visible = remember(folders, filter) { folders.orEmpty().filter { it.name.contains(filter.trim(), ignoreCase = true) } }
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(visible, key = { it.id }) { row ->
                        val checked = row.id in current.selected
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).heightIn(min = 52.dp).semantics { selected = checked }
                                .clickable(enabled = !saving) {
                                    draft = draft?.toggle(row.id)
                                    failed = false
                                },
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked, onCheckedChange = null, enabled = !saving)
                                Text(row.name, Modifier.weight(1f).padding(horizontal = 12.dp))
                                Text(row.count.toString(), style = MaterialTheme.typography.labelMedium)
                            }
                            if (!row.isDefault) IconButton({ editing = row }, enabled = !saving) {
                                Icon(Icons.Default.Edit, stringResource(R.string.device_folder_edit, row.name), Modifier.size(18.dp))
                            } else Spacer(Modifier.width(48.dp))
                        }
                    }
                    if (visible.isEmpty()) item { Text(stringResource(R.string.device_no_folders), Modifier.padding(vertical = 12.dp)) }
                    item { TextButton({ creating = true }, enabled = !saving) { Text(stringResource(R.string.libscope_create)) } }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.device_selection, current.selected.size), Modifier.weight(1f))
                    TextButton(dismiss, enabled = !saving) { Text(stringResource(R.string.storage_cancel)) }
                    Button(::finish, enabled = !saving && (!addOnly || current.selected.isNotEmpty())) {
                        Text(stringResource(R.string.account_done))
                    }
                }
            }
        }
    }
    if (creating && current != null) NameDialog("", { creating = false }, hint = R.string.storage_example) { name ->
        val id = create(name)
        val rows = folders.orEmpty()
        folders = rows.takeWhile { it.isDefault } + LocalLibrary(id, name, 0) + rows.dropWhile { it.isDefault }
        draft = current.copy(selected = current.selected + id)
        filter = ""
    }
    editing?.let { row ->
        NameDialog(row.name, { editing = null }) { name ->
            rename(row.id, name)
            folders = folders.orEmpty().map { if (it.id == row.id) it.copy(name = name) else it }
            filter = ""
        }
    }
}
