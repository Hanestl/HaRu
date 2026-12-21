package com.hanestl.flule34

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.downloads.*
import com.hanestl.flule34.player.LocalVideoDialog
import com.hanestl.flule34.storage.LibraryPicker
import com.hanestl.flule34.storage.LocalStore
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun OfflineAction(label: Int, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth(), enabled = enabled) {
        Icon(icon, null)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(label), Modifier.weight(1f))
    }
}

// Never ask either site for account actions, playable details or playlist membership here.
@Composable
internal fun InvalidLocalActions(video: Video, store: LocalStore, removeLabel: Int? = null,
    remove: (() -> Unit)? = null, dismiss: () -> Unit = {}) {
    val context = LocalContext.current
    val app = app()
    var picker by remember(video) { mutableStateOf(false) }
    var local by remember(video) { mutableStateOf<Detail?>(null) }
    var playing by remember(video) { mutableStateOf(false) }
    val revision by downloadChanges.records.collectAsState()
    LaunchedEffect(video, revision) {
        local = withContext(Dispatchers.IO) {
            try {
                val row = app.downloads().firstOrNull {
                    it.video.storageId == video.storageId && it.complete && it.path.isNotBlank() && app.validFile(it)
                }
                row?.let { Detail(video, listOf(Stream(it.path, it.quality))) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }
    fun copy(value: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("HaRu", value))
        dismiss()
    }
    if (local != null) OfflineAction(R.string.invalid_play_local, Icons.Outlined.PlayArrow) { playing = true }
    OfflineAction(R.string.invalid_copy_title, Icons.Outlined.ContentCopy) { copy(video.title) }
    OfflineAction(R.string.invalid_copy_link, Icons.Outlined.Link) { copy(video.copy(title = "").shareText()) }
    OfflineAction(R.string.invalid_folders, Icons.Outlined.FavoriteBorder) { picker = true }
    if (removeLabel != null && remove != null) {
        OfflineAction(removeLabel, Icons.Outlined.RemoveCircleOutline) { dismiss(); remove() }
    }
    if (picker) LibraryPicker(video, store) { picker = false }
    if (playing) local?.let { LocalVideoDialog(it) { playing = false } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InvalidVideoMenu(video: Video, store: LocalStore, removeLabel: Int,
    remove: (() -> Unit)?, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var checking by remember(video) { mutableStateOf(false) }
    var message by remember(video) { mutableIntStateOf(0) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.VideocamOff, null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.invalid_title), style = MaterialTheme.typography.titleMedium)
            }
            Text(video.title, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message != 0) Text(stringResource(message), style = MaterialTheme.typography.bodySmall)
            OfflineAction(R.string.invalid_recheck, Icons.Outlined.Refresh, enabled = !checking) {
                checking = true
                message = 0
                scope.launch {
                    try {
                        val known = VideoAvailability.check(video)
                        when {
                            !known -> message = R.string.invalid_uncertain
                            video.storageId in VideoAvailability.invalid.value -> message = R.string.invalid_still_gone
                            else -> close()
                        }
                    } finally { checking = false }
                }
            }
            HorizontalDivider()
            InvalidLocalActions(video, store, removeLabel, remove, close)
        }
    }
}
