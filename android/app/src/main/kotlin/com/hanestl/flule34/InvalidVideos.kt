package com.hanestl.flule34

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.storage.LocalStore
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun isUnavailable(video: Video): Boolean {
    val id = video.storageId
    val missing by VideoAvailability.invalid.collectAsState()
    return remember(id) { derivedStateOf { id in missing } }.value
}

@Composable
internal fun InvalidBadge(video: Video, modifier: Modifier = Modifier) {
    if (!isUnavailable(video)) return
    Surface(modifier.padding(4.dp), shape = RoundedCornerShape(5.dp),
        color = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError) {
        Text(stringResource(R.string.invalid_badge), Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun InvalidDetail(video: Video, failure: LoadIssue?, back: () -> Unit, retry: () -> Unit, verify: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(vertical = 48.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
            Icon(Icons.Outlined.VideocamOff, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.error)
            Text(stringResource(R.string.invalid_title), style = MaterialTheme.typography.titleLarge)
            Text(video.title, maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(stringResource(R.string.invalid_detail, video.site.label), textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (failure) {
                null -> LinearProgressIndicator()
                LoadIssue.VERIFY -> Button(onClick = verify) { Text(stringResource(R.string.feed_verify)) }
                else -> {
                    if (failure != LoadIssue.GENERIC) Text(stringResource(failure.messageId))
                    Button(onClick = retry) { Text(stringResource(R.string.haru_retry)) }
                }
            }
            HorizontalDivider()
            InvalidLocalActions(video, app().store)
        }
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.haru_go_back)) }
    }
}

@Composable
internal fun InvalidFolderManagement(id: Long, store: LocalStore, loadAll: suspend () -> List<Video>,
    dismiss: () -> Unit) = key(store, id) {
    InvalidFolderDialog(loadAll, VideoAvailability::check, { store.removeFromFolder(id, it) }, close = dismiss)
}

@Composable
internal fun InvalidFolderDialog(
    loadAll: suspend () -> List<Video>, check: suspend (Video) -> Boolean,
    remove: suspend (List<Video>) -> Unit,
    invalid: kotlinx.coroutines.flow.StateFlow<Set<String>> = VideoAvailability.invalid,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<Video>?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<Inspection?>(null) }
    // A previous badge is a useful hint. After a new scan only offer removal for entries
    // verified in this pass, never the inconclusive or unvisited tail of a stopped scan.
    var verified by remember { mutableStateOf<Set<String>?>(null) }
    val ids by invalid.collectAsState()
    val known = remember(entries, ids, verified) {
        invalidInFolder(entries.orEmpty(), verified?.let { ids.intersect(it) } ?: ids)
    }
    LaunchedEffect(Unit) {
        try { entries = loadAll().distinctBy { it.storageId } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val videos = entries.orEmpty()
    fun dismiss() {
        if (!deleting) { job?.cancel(); close() }
    }
    AlertDialog(onDismissRequest = ::dismiss, title = { Text(stringResource(R.string.invalid_manage)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if ((entries == null && !failed) || deleting) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (entries != null) {
                    Text(stringResource(R.string.invalid_count, videos.size, known.size), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.invalid_scope))
                    for (item in known.take(3)) {
                        Text("• ${item.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                    Text(stringResource(R.string.invalid_network), style = MaterialTheme.typography.bodySmall)
                    report?.let { status ->
                        if (job != null) LinearProgressIndicator(progress = { status.checked.toFloat() / videos.size.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.invalid_checked, status.checked, videos.size, status.uncertain))
                        if (status.stopped) Text(stringResource(R.string.invalid_stopped))
                    }
                    OutlinedButton(enabled = !deleting && job == null && videos.isNotEmpty(), onClick = {
                        failed = false
                        report = Inspection()
                        verified = null
                        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            val confirmed = mutableSetOf<String>()
                            try {
                                inspectFolder(videos, { video ->
                                    check(video).also { if (it) confirmed.add(video.storageId) }
                                }) { report = it }
                                verified = confirmed
                            } finally { job = null }
                        }
                        job?.start()
                    }) { Text(stringResource(R.string.invalid_scan)) }
                }
                if (failed) Text(stringResource(R.string.storage_error), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (known.isNotEmpty() && job == null) {
                TextButton(enabled = !deleting, onClick = {
                    val confirmed = known
                    deleting = true
                    failed = false
                    scope.launch {
                        try {
                            val current = loadAll().mapTo(hashSetOf()) { it.storageId }
                            currentCoroutineContext().ensureActive()
                            val targets = invalidInFolder(confirmed, invalid.value.intersect(current))
                            if (targets.isNotEmpty()) remove(targets)
                            Toast.makeText(context, resources.getString(R.string.invalid_done, targets.size), Toast.LENGTH_SHORT).show()
                            close()
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { failed = true }
                        finally { deleting = false }
                    }
                }) { Text(stringResource(R.string.invalid_clean, known.size), color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = {
            TextButton(enabled = !deleting, onClick = ::dismiss) { Text(stringResource(android.R.string.cancel)) }
        })
}
