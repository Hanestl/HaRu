package com.hanestl.flule34.downloads

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil3.compose.AsyncImage
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.player.VideoPlayer
import com.hanestl.flule34.player.chooseStream
import kotlinx.coroutines.*

internal fun Context.downloadToast(id: Int, vararg args: Any) = Toast.makeText(this, getString(id, *args), Toast.LENGTH_SHORT).show()

private fun CoroutineScope.action(context: Context, block: suspend () -> Unit) = launch {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        context.downloadToast(R.string.downloads_error)
    }
}

@Composable
fun DownloadButton(detail: Detail, trigger: (@Composable (() -> Unit) -> Unit)? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as HaruApp
    val scope = rememberCoroutineScope()
    val gate = permissionGate(app)
    val choices = remember(detail) { detail.streams.filter { it.downloadable }.distinctBy { it.quality.trim() } }
    var open by remember(detail) { mutableStateOf(false) }
    fun download(stream: Stream) {
        open = false
        gate {
            scope.action(context) {
                val added = app.enqueue(detail.video, stream.quality)
                context.downloadToast(if (added) R.string.downloads_queued else R.string.downloads_duplicate)
            }
        }
    }
    fun chooseQuality() {
        when {
            choices.isEmpty() -> context.downloadToast(R.string.downloads_source)
            app.prefs.getBoolean("askDownloadQuality", true) -> open = true
            else -> chooseStream(choices, app.prefs.getString("downloadQuality", "auto") ?: "auto")?.let(::download)
        }
    }
    if (trigger != null) trigger(::chooseQuality)
    else OutlinedButton(onClick = ::chooseQuality, enabled = choices.isNotEmpty(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
        Icon(Icons.Default.Download, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.downloads_add))
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.downloads_quality)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                choices.forEach { stream ->
                    ListItem(
                        headlineContent = { Text(stream.quality.ifBlank { "MP4" }) },
                        leadingContent = { Icon(Icons.Default.Download, null) },
                        modifier = Modifier.clickable { download(stream) }
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) } }
    )
}

internal class DownloadOperations {
    private val active = mutableStateMapOf<String, Unit>()
    val busy get() = active.isNotEmpty()
    operator fun contains(id: String) = active.containsKey(id)

    // All claims and releases run on the screen scope, not inside recycled list items.
    suspend fun run(ids: List<String>, block: suspend () -> Unit) {
        if (ids.any { it in this }) return
        ids.forEach { active[it] = Unit }
        try {
            block()
        } finally {
            ids.forEach { active.remove(it) }
        }
    }
}

@Composable
fun DownloadsScreen(onVideo: (Video) -> Unit, onSettings: () -> Unit, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as HaruApp
    val scope = rememberCoroutineScope()
    val gate = permissionGate(app)
    val listState = rememberLazyListState()
    var records by remember { mutableStateOf<List<Download>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    // Only save the record identity. A retry can replace the file under the same id.
    var selection by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    var playing by remember { mutableStateOf<Download?>(null) }
    fun select(row: Download?) {
        selection = row?.let { it.id to it.task }
        playing = row
    }
    var deletion by remember { mutableStateOf<DownloadRemoval?>(null) }
    val operations = remember { DownloadOperations() }
    fun perform(row: Download, action: suspend () -> Unit) {
        scope.action(context) { operations.run(listOf(row.id), action) }
    }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    LaunchedEffect(refresh) {
        downloadChanges.records.collect {
            try {
                val loaded = app.downloads()
                records = loaded
                if (playing == null) selection?.let { (id, task) ->
                    val row = loaded.firstOrNull { it.id == id && it.task == task && it.complete && it.path.isNotBlank() }
                    select(row?.takeIf { withContext(Dispatchers.IO) { app.validFile(it) } })
                }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (playing == null) selection = null
                failed = true
            }
        }
    }
    val local = playing
    if (selection != null && local == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (local != null) {
        BackHandler { select(null) }
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { select(null) }) { Icon(Icons.Default.Close, stringResource(android.R.string.cancel)) }
                Text(local.video.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val detail = remember(local) { Detail(local.video, listOf(Stream(local.path, local.quality))) }
            VideoPlayer(detail)
        }
        return
    }
    val rows = records.orEmpty()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.haru_go_back))
                }
                Text(stringResource(R.string.downloads_title), Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = { deletion = DownloadRemoval(rows, bulk = true) }, enabled = rows.isNotEmpty() && !operations.busy) {
                Icon(Icons.Outlined.DeleteSweep, stringResource(R.string.downloads_clear))
            }
            IconButton(onClick = onSettings) {
                Icon(Icons.Outlined.Settings, stringResource(R.string.downloads_settings))
            }
        }
        if (failed || rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    failed -> TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.downloads_retry)) }
                    records == null -> CircularProgressIndicator()
                    else -> Text(stringResource(R.string.downloads_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else TopLazyColumn(state = listState,
            contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 24.dp)) {
            item {
                val totals = remember(rows) { rows.downloadSummary() }
                Text(stringResource(R.string.downloads_summary, rows.size, totals.completed,
                    Formatter.formatShortFileSize(context, totals.bytes)),
                    Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
            items(rows, key = { it.id }) { row ->
                DownloadRow(row, refresh, row.id in operations, onVideo,
                    onRemove = { deletion = DownloadRemoval(listOf(row), bulk = false, file = it) },
                    onPause = { perform(row) { app.pause(row) } },
                    onRecheck = { refresh++ },
                    onRetry = { confirmed ->
                        gate { perform(row) {
                            if (!app.restart(row, confirmed)) {
                                refresh++
                                context.downloadToast(R.string.downloads_recheck)
                            }
                        } }
                    },
                    onPlay = { external ->
                        perform(row) {
                            when (withContext(Dispatchers.IO) { app.fileStatus(row) }) {
                                DownloadFileStatus.VALID -> if (!external) select(row) else {
                                    val intent = withContext(Dispatchers.IO) { app.externalVideoIntent(row.path, row.name) }
                                    try {
                                        if (intent == null) context.downloadToast(R.string.downloads_external_failed)
                                        else context.startActivity(intent)
                                    } catch (_: ActivityNotFoundException) {
                                        context.downloadToast(R.string.downloads_external_failed)
                                    } catch (_: SecurityException) {
                                        context.downloadToast(R.string.downloads_external_failed)
                                    }
                                }
                                DownloadFileStatus.INVALID -> { refresh++; context.downloadToast(R.string.downloads_invalid) }
                                DownloadFileStatus.UNAVAILABLE -> { refresh++; context.downloadToast(R.string.downloads_unavailable) }
                            }
                        }
                    }
                )
            }
        }
    }
    deletion?.let { selection ->
        DeleteDialog(selection, { deletion = null }) { mode ->
            deletion = null
            scope.action(context) {
                operations.run(selection.rows.map { it.id }) {
                    val result = app.removeDownloads(selection.rows, mode)
                    context.downloadToast(result.messageId, result.deleted, result.failed)
                }
            }
        }
    }
}

@Composable
private fun DownloadRow(
    row: Download, refresh: Int, busy: Boolean, onVideo: (Video) -> Unit, onRemove: (DownloadFileStatus?) -> Unit,
    onPause: () -> Unit, onRecheck: () -> Unit, onRetry: (Boolean) -> Unit, onPlay: (external: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as HaruApp
    var fileState by remember(row, refresh) { mutableStateOf<DownloadFileStatus?>(null) }
    LaunchedEffect(row, refresh) {
        if (row.complete && row.path.isNotBlank()) fileState = withContext(Dispatchers.IO) { app.fileStatus(row) }
    }
    // Keep the frequently changing counters local to this card, not the ordered list.
    val display = if (row.state == "running") {
        val progress by downloadChanges.progress.collectAsState()
        val counters by remember(row.task) { derivedStateOf { progress[row.task] } }
        counters?.let { row.copy(bytes = it.bytes, total = it.total) } ?: row
    } else row
    DownloadCard(display, fileState, app.prefs.getBoolean("blurThumbnails", false), onVideo, { onRemove(fileState) },
        onPause, onRecheck, onRetry, onPlay, busy)
}

@Composable
internal fun DownloadCard(
    row: Download, fileState: DownloadFileStatus?, blur: Boolean, onVideo: (Video) -> Unit, onRemove: () -> Unit,
    onPause: () -> Unit, onRecheck: () -> Unit, onRetry: (Boolean) -> Unit, onPlay: (external: Boolean) -> Unit,
    busy: Boolean = false,
) {
    var confirmCopy by remember(row) { mutableStateOf(false) }
    if (confirmCopy) RedownloadDialog({ confirmCopy = false }) {
        confirmCopy = false
        onRetry(true)
    }
    val context = LocalContext.current
    val status = when {
        row.complete && row.path.isBlank() -> R.string.downloads_invalid
        row.complete && fileState == null -> R.string.downloads_checking
        row.complete && fileState == DownloadFileStatus.UNAVAILABLE -> R.string.downloads_unavailable
        row.complete && fileState == DownloadFileStatus.INVALID -> R.string.downloads_invalid
        row.complete -> R.string.downloads_done
        !row.active && row.hasUnverifiedDocument -> R.string.downloads_pending_copy
        row.state == "running" && row.path.isNotBlank() -> R.string.downloads_publishing
        row.connecting -> R.string.downloads_connecting
        row.state == "running" -> R.string.downloads_running
        row.state == "paused" -> R.string.downloads_paused
        row.state == "queued" -> R.string.downloads_queued
        row.state == "waiting_to_retry" -> R.string.downloads_waiting
        row.error == "storage" -> R.string.downloads_storage
        row.error == "source" -> R.string.downloads_source
        row.error == "network" -> R.string.downloads_network
        else -> R.string.downloads_interrupted
    }
    val invalid = status == R.string.downloads_invalid
    val progress = row.displayProgress(fileState)
    val label = stringResource(status)
    val description = when {
        row.complete -> Formatter.formatShortFileSize(context, row.storedBytes) + " · " + label
        row.connecting || row.total <= 0 || !row.active && row.state != "paused" -> label
        else -> label + " · " + Formatter.formatShortFileSize(context, row.bytes) + " / " +
            Formatter.formatShortFileSize(context, row.total)
    }
    Card(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("download-${row.id}")) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xff25252d))
            .clickable { onVideo(row.video) }, contentAlignment = Alignment.Center) {
            Icon(Icons.Default.VideoFile, null, Modifier.size(48.dp), tint = Color.White.copy(alpha = .54f))
            if (row.video.thumbnail.isNotBlank() && (!blur || Build.VERSION.SDK_INT >= 31)) {
                AsyncImage(model = row.video.thumbnail, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize().then(if (blur) Modifier.blur(16.dp) else Modifier))
            }
            Text(row.quality, Modifier.align(Alignment.BottomStart).padding(8.dp)
                .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(5.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
                color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, end = 8.dp, bottom = 8.dp)) {
            Text(row.video.title, Modifier.fillMaxWidth().clickable { onVideo(row.video) }, maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(10.dp))
            if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(),
                color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            else if (row.active || row.state == "paused") LinearProgressIndicator(Modifier.fillMaxWidth())
            Spacer(Modifier.height(7.dp))
            Text(description, style = MaterialTheme.typography.labelMedium,
                color = if (invalid || row.error.isNotBlank()) MaterialTheme.colorScheme.error else LocalContentColor.current)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    when {
                        row.active -> IconButton(onClick = onPause) { Icon(Icons.Default.PauseCircleOutline, stringResource(R.string.downloads_pause)) }
                        row.complete && fileState == DownloadFileStatus.VALID -> {
                            IconButton(onClick = { onPlay(false) }) { Icon(Icons.Default.PlayCircleOutline, stringResource(R.string.downloads_play)) }
                            IconButton(onClick = { onPlay(true) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.downloads_external)) }
                        }
                        row.complete && fileState == DownloadFileStatus.UNAVAILABLE -> {
                            IconButton(onClick = onRecheck) {
                                Icon(Icons.Default.Refresh, stringResource(R.string.downloads_recheck))
                            }
                            TextButton(onClick = { confirmCopy = true }) { Text(stringResource(R.string.downloads_again)) }
                        }
                        row.hasUnverifiedDocument -> {
                            IconButton(onClick = { onRetry(false) }) {
                                Icon(Icons.Default.Refresh, stringResource(R.string.downloads_recheck))
                            }
                            TextButton(onClick = { confirmCopy = true }) { Text(stringResource(R.string.downloads_again)) }
                        }
                        row.state == "paused" -> IconButton(onClick = { onRetry(false) }) { Icon(Icons.Default.PlayArrow, stringResource(R.string.downloads_resume)) }
                        row.canRetry(fileState) -> IconButton(onClick = { onRetry(false) }) { Icon(Icons.Default.Refresh, stringResource(R.string.downloads_retry)) }
                    }
                    IconButton(onClick = onRemove) { Icon(Icons.Default.DeleteOutline, stringResource(R.string.downloads_delete)) }
                }
            }
        }
    }
}

@Composable
internal fun RedownloadDialog(dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.downloads_again)) },
        text = { Text(stringResource(R.string.downloads_again_hint)) },
        dismissButton = { TextButton(dismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = { Button(confirm) { Text(stringResource(R.string.downloads_again)) } })
}

internal data class DownloadRemoval(val rows: List<Download>, val bulk: Boolean, val file: DownloadFileStatus? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeleteDialog(request: DownloadRemoval, close: () -> Unit, confirm: (DeleteMode) -> Unit) {
    if (!request.bulk) {
        val row = request.rows.single()
        val invalid = row.complete && (row.path.isBlank() || request.file == DownloadFileStatus.INVALID)
        val allowFile = request.file == DownloadFileStatus.VALID && row.canDeleteFile(row)
        val message = when {
            invalid -> R.string.downloads_invalid_hint
            row.complete && !allowFile -> R.string.downloads_unverified_hint
            row.complete -> R.string.downloads_ready_hint
            else -> R.string.downloads_partial_hint
        }
        AlertDialog(onDismissRequest = close,
            title = { Text(stringResource(if (invalid) R.string.downloads_invalid_title else R.string.downloads_one_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(row.video.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(message))
                }
            },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { confirm(DeleteMode.RECORDS) }) { Text(stringResource(R.string.downloads_only_record)) }
                    if (allowFile) Button(onClick = { confirm(DeleteMode.FILES) }) {
                        Text(stringResource(R.string.downloads_one_file))
                    }
                }
            })
        return
    }
    var selected by remember(request) { mutableStateOf<DeleteMode?>(null) }
    val mode = selected
    if (mode == null) {
        ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DeleteMode.entries.forEach { option ->
                    val (icon, title, hint) = when (option) {
                        DeleteMode.RECORDS -> Triple(Icons.Default.ListAlt, R.string.downloads_records, R.string.downloads_keep_hint)
                        DeleteMode.INVALID -> Triple(Icons.Default.DeleteOutline, R.string.downloads_cleanup, R.string.downloads_invalid_hint)
                        DeleteMode.FILES -> Triple(Icons.Default.DeleteForever, R.string.downloads_files, R.string.downloads_files_hint)
                    }
                    ListItem(headlineContent = { Text(stringResource(title)) },
                        supportingContent = { Text(stringResource(hint)) },
                        leadingContent = { Icon(icon, null) }, modifier = Modifier.clickable { selected = option })
                }
            }
        }
    } else {
        val hint = when (mode) {
            DeleteMode.RECORDS -> R.string.downloads_keep_hint
            DeleteMode.INVALID -> R.string.downloads_invalid_hint
            DeleteMode.FILES -> R.string.downloads_files_hint
        }
        AlertDialog(onDismissRequest = close,
            title = { Text(stringResource(R.string.downloads_confirm)) },
            text = { Text(stringResource(hint)) },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = { Button(onClick = { confirm(mode) }) { Text(stringResource(R.string.downloads_confirm_action)) } })
    }
}
