package com.hanestl.flule34.account

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.Cover
import com.hanestl.flule34.R
import com.hanestl.flule34.TopLazyColumn
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.player.playbackAction
import com.hanestl.flule34.player.playbackMessage
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first

// Keep one player in the first slot across rotation, tab changes and fullscreen. The
// panel gets all remaining height in portrait and a separate column on short wide screens.
@Composable
internal fun QueueWorkspace(fullscreen: Boolean, player: @Composable () -> Unit, panel: @Composable () -> Unit) {
    val state = rememberSaveableStateHolder()
    Layout(content = {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { player() }
        if (!fullscreen) state.SaveableStateProvider("queue-panel") { Box(Modifier.fillMaxSize()) { panel() } }
    }, modifier = Modifier.fillMaxSize()) { children, bounds ->
        val width = bounds.maxWidth
        val height = bounds.maxHeight
        val split = !fullscreen && width >= 560.dp.roundToPx() && width > height
        val videoWidth = when {
            !split -> width
            else -> minOf(width * 55 / 100, width - 300.dp.roundToPx())
        }
        val videoHeight = if (fullscreen || split) height else minOf(width * 9 / 16, height * 45 / 100)
        val surface = children.first().measure(Constraints.fixed(videoWidth, videoHeight))
        val controls = children.getOrNull(1)?.measure(if (split) Constraints.fixed(width - videoWidth, height)
            else Constraints.fixed(width, height - videoHeight))
        layout(width, height) {
            surface.placeRelative(0, 0)
            if (split) controls?.placeRelative(videoWidth, 0) else controls?.placeRelative(0, videoHeight)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueuePanel(
    videos: List<Video>, index: Int, invalid: Set<String>, mode: QueueMode, loading: Boolean,
    hasPrevious: Boolean, onMode: (QueueMode) -> Unit,
    onPrevious: () -> Unit, onNext: () -> Unit, onSelect: (Int) -> Unit,
    retry: (() -> Unit)?, onAppend: (() -> Unit)? = null, onAppendRetry: (() -> Unit)? = null,
    appendIssue: LoadIssue? = null, retryIssue: LoadIssue = LoadIssue.GENERIC,
    info: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { 2 }
    val list = rememberLazyListState(index)
    // Preserve the list anchor on mode changes, background advances, and fullscreen return.
    var located by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(pager.settledPage) {
        if (!located && pager.settledPage == 1) {
            if (!list.isScrollInProgress) list.scrollToItem(index)
            located = true
        }
    }
    val append by rememberUpdatedState(onAppend)
    if (pager.settledPage == 1 && onAppend != null && appendIssue == null) {
        LaunchedEffect(list, videos.size) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.key == "queue-footer" }
                .first { it }
            append?.invoke()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val compact = maxHeight < (if (retry != null) 290.dp else 240.dp) || maxWidth < 300.dp || fontScale > 1.35f
        Column(Modifier.fillMaxSize()) {
            QueueControls(mode, !loading, hasPrevious, compact, onMode, onPrevious, onNext)
            if (retry != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(retryIssue.playbackMessage(R.string.queue_load_failed)), Modifier.weight(1f), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(retry) { Text(stringResource(retryIssue.playbackAction(R.string.haru_retry))) }
                }
            }
            PrimaryTabRow(pager.currentPage, containerColor = MaterialTheme.colorScheme.background) {
                repeat(2) { tab ->
                    val label = if (tab == 0) stringResource(R.string.queue_panel_info)
                        else stringResource(R.string.queue_panel_list, videos.size)
                    Tab(selected = pager.currentPage == tab,
                        onClick = { scope.launch { pager.animateScrollToPage(tab) } },
                        selectedContentColor = MaterialTheme.colorScheme.primary,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.heightIn(min = 48.dp).testTag(if (tab == 0) "queue-info-tab" else "queue-list-tab")) {
                        Text(label, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).testTag("queue-pager")) { page ->
                if (page == 0) info() else TopLazyColumn(Modifier.fillMaxSize().testTag("queue-items"), list) {
                    itemsIndexed(videos, key = { _, item -> item.storageId }) { at, item ->
                        QueueEntry(item, at, at == index, item.storageId in invalid, loading) { onSelect(at) }
                    }
                    if (onAppend != null) item(key = "queue-footer") {
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                            if (appendIssue != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(appendIssue.playbackMessage(R.string.feed_failed)),
                                    style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                TextButton(onAppendRetry ?: onAppend, Modifier.testTag("queue-append-retry")) {
                                    Text(stringResource(appendIssue.playbackAction(R.string.haru_retry)))
                                }
                            } else CircularProgressIndicator(Modifier.size(24.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueControls(
    mode: QueueMode, enabled: Boolean, hasPrevious: Boolean, compact: Boolean,
    onMode: (QueueMode) -> Unit, previous: () -> Unit, next: () -> Unit,
) {
    val spacing = if (compact) 4.dp else 8.dp
    val padding = PaddingValues(horizontal = 2.dp, vertical = 4.dp)
    val controlHeight = (38f * LocalDensity.current.fontScale + 10f).coerceIn(48f, 78f).dp
    Row(Modifier.fillMaxWidth().padding(horizontal = spacing, vertical = 6.dp).height(controlHeight),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing)) {
        val cell = Modifier.weight(1f).fillMaxHeight()
        FilledTonalButton(previous, cell.testTag("queue-previous"), enabled = enabled && hasPrevious,
            shape = MaterialTheme.shapes.medium, contentPadding = padding) {
            Icon(Icons.Default.SkipPrevious, stringResource(R.string.queue_previous), Modifier.size(20.dp))
            if (!compact) {
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.queue_panel_previous), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        FilledTonalButton(next, cell.testTag("queue-next"), enabled = enabled,
            shape = MaterialTheme.shapes.medium, contentPadding = padding) {
            if (!compact) {
                Text(stringResource(R.string.queue_panel_next), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(4.dp))
            }
            Icon(Icons.Default.SkipNext, stringResource(R.string.queue_next), Modifier.size(20.dp))
        }
        var open by remember { mutableStateOf(false) }
        val label = stringResource(R.string.queue_mode)
        Box(cell) {
            OutlinedButton({ open = true }, Modifier.fillMaxSize().testTag("queue-mode")
                .semantics { contentDescription = label }, enabled = enabled,
                shape = MaterialTheme.shapes.medium, contentPadding = padding) {
                Text(stringResource(mode.label), Modifier.weight(1f, fill = false), maxLines = 2,
                    textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
                    style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium)
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
            }
            DropdownMenu(open, { open = false }) {
                for (item in QueueMode.entries) DropdownMenuItem(
                    modifier = Modifier.testTag("queue-mode-${item.name}").semantics { selected = item == mode },
                    text = { Text(stringResource(item.label)) }, enabled = enabled,
                    onClick = { open = false; onMode(item) },
                    trailingIcon = { if (item == mode) Icon(Icons.Default.Check, null) },
                )
            }
        }
    }
}

@Composable
private fun QueueEntry(item: Video, index: Int, selected: Boolean, missing: Boolean, loading: Boolean, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(if (selected) colors.secondaryContainer else colors.surface)
        .testTag("queue-entry-$index").selectable(selected, enabled = !loading && !missing, onClick = select)
        .heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (selected) Icon(Icons.Default.PlayArrow, null, Modifier.size(24.dp), tint = colors.primary)
        else Text("${index + 1}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        if (item.thumbnail.isNotBlank()) Cover(item, Modifier.width(84.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 2, style = MaterialTheme.typography.titleSmall, overflow = TextOverflow.Ellipsis,
                color = when { missing -> colors.onSurfaceVariant; selected -> colors.primary; else -> colors.onSurface })
            Text(if (missing) stringResource(R.string.local_queue_invalid) else item.site.label,
                color = if (missing) colors.error else colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        }
    }
}
