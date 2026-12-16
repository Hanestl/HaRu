package com.hanestl.flule34.account

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.player.PlaybackPauseHandle
import com.hanestl.flule34.translate.TranslatedText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.loadIssue
import com.hanestl.flule34.player.VideoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

internal sealed interface QueueStep {
    data object End : QueueStep
    data object Replay : QueueStep
    data class Select(val index: Int) : QueueStep
}

internal enum class QueueMode(val label: Int) {
    ORDER(R.string.queue_order), ONE(R.string.player_loop), ALL(R.string.queue_all);

    fun next(index: Int, size: Int): QueueStep = when {
        index + 1 < size -> QueueStep.Select(index + 1)
        this != ALL || size == 0 -> QueueStep.End
        size == 1 -> QueueStep.Replay
        else -> QueueStep.Select(0)
    }
}

// A detail request on R34V may mark an unplayed item as watched.
internal fun lookAhead(videos: List<Video>, index: Int) =
    videos.asSequence().drop(index + 1).take(2).takeWhile { it.site == Site.HANIME }.toList()

// Only keep details for this queue session. Never persist stream URLs or headers.
internal class QueueDetails {
    private val entries = linkedMapOf<Pair<Site, String>, Detail>()

    suspend fun get(video: Video, load: suspend (Video) -> Detail): Detail {
        val key = video.site to video.id
        entries[key]?.let { return it }
        val result = load(video)
        entries[key] = result
        if (entries.size > 6) entries.remove(entries.keys.first())
        return result
    }
}

internal data class QueueRequest(val index: Int, val notifyEnd: Boolean = false, val targetId: String? = null)

// The library destination owns one live queue. Only the shelf slot is saved in a Bundle;
// the active detail (including signed streams), cursor and pending selection stay in memory.
internal class QueueSession(start: Video) {
    var shelf: QueueShelf? = null
    var current by mutableStateOf(start)
    var detail by mutableStateOf<Detail?>(null)
    var pending: QueueRequest? = null
    var failure by mutableStateOf<QueueRequest?>(null)
    val pause = PlaybackPauseHandle()
}

private class QueueStore : ViewModel() {
    var active: PlaylistQueue? = null
}

internal class PlaylistQueue(val slot: String, val key: ShelfKey? = null) {
    var session by mutableStateOf<QueueSession?>(null)
        private set

    fun open(video: Video) { session = QueueSession(video) }
    fun close() { session = null }
}

@Composable
internal fun rememberPlaylistQueue(key: ShelfKey? = null): PlaylistQueue {
    val slot = rememberSaveable { java.util.UUID.randomUUID().toString() }
    val store = viewModel { QueueStore() }
    val queue = remember(store, slot, key) {
        store.active?.takeIf { it.slot == slot && it.key == key } ?: PlaylistQueue(slot, key)
    }
    val activity = LocalActivity.current
    DisposableEffect(queue, activity) {
        store.active = queue
        onDispose {
            if (activity?.isChangingConfigurations != true && store.active === queue) {
                store.active = null
                queue.close()
            }
        }
    }
    return queue
}

@Composable
internal fun PlaylistDialog(
    videos: List<Video>, start: Video, end: Boolean, loadMore: suspend () -> Unit, close: () -> Unit,
    title: String,
    loadDetail: (suspend (Video) -> Detail)? = null,
    queuePages: ShelfPages? = null,
    session: QueueSession = remember { QueueSession(start) },
    destinations: NavGraphBuilder.(NavHostController) -> Unit = { videoDestinations(it) },
) {
    val app = app()
    var mode by rememberSaveable { mutableStateOf(QueueMode.ORDER) }
    val cache = remember { QueueDetails() }
    val detail = session.detail
    var loading by remember(session) { mutableStateOf(session.pending != null || detail == null && session.failure == null) }
    val failedTarget = session.failure
    val messages = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val lastMessage = stringResource(R.string.queue_last)
    var verify by remember { mutableStateOf(false) }
    var showList by rememberSaveable { mutableStateOf(false) }
    // Only unfiltered queues are backed by live shelf pages. Their caller may not
    // recompose between successive page loads while the activity is stopped.
    val latestVideos by rememberUpdatedState(videos)
    val latestEnd by rememberUpdatedState(end)
    fun entries() = queuePages?.content?.videos ?: latestVideos
    fun complete() = queuePages?.end ?: latestEnd
    fun repeatCurrent() = mode == QueueMode.ONE || (mode == QueueMode.ALL && complete() && entries().size == 1)
    // Read the live cursor from callbacks too: there may be no frames between background advances.
    fun currentIndex(): Int {
        val current = session.current
        return entries().indexOfFirst { it.site == current.site && it.id == current.id }
    }
    fun QueueRequest.resolve() = targetId?.let { id -> entries().indexOfFirst { it.id == id } } ?: index
    val index = currentIndex()
    val video = entries().getOrNull(index)
    if (video == null) {
        LaunchedEffect(session) { close() }
        return
    }
    val pause = session.pause

    suspend fun switch(request: QueueRequest) {
        val requested = request.resolve()
        var target = requested
        try {
            if (requested == entries().size && !complete()) {
                loadMore()
                if (queuePages == null) snapshotFlow { latestVideos.size > requested || latestEnd }.first { it }
                else check(entries().size > requested || complete())
            }
            val items = entries()
            if (requested >= items.size) {
                when (val step = mode.next(currentIndex(), items.size)) {
                    QueueStep.End -> {
                        if (request.notifyEnd) scope.launch { messages.showSnackbar(lastMessage) }
                        return
                    }
                    QueueStep.Replay -> {
                        pause.replayQueueItem()
                        return
                    }
                    is QueueStep.Select -> target = step.index
                }
            }
            val item = items.getOrNull(target) ?: return
            session.pending = request.copy(index = target, targetId = item.id)
            val loaded = cache.get(item) { loadDetail?.invoke(it) ?: app.api.detail(it) }
            currentCoroutineContext().ensureActive()
            // Commit only after a successful load. The active binding starts the next
            // item immediately; recomposition merely displays the new cursor.
            pause.queueDetail = loaded
            pause.selectQueueItem?.invoke(loaded, repeatCurrent())
            session.detail = loaded
            session.current = item
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            session.failure = session.pending ?: request.copy(index = target)
            verify = e.loadIssue() == LoadIssue.VERIFY
        } finally {
            if (currentCoroutineContext().isActive) {
                session.pending = null
                pause.endQueueSwitch()
            }
            loading = false
        }
    }
    fun select(target: Int, notifyEnd: Boolean = false) {
        if (loading) return
        messages.currentSnackbarData?.dismiss()
        session.failure = null
        showList = false
        if (target == currentIndex() && session.detail != null) return
        // Claim synchronously, then leave the Media3 listener before replacing its source.
        loading = true
        pause.beginQueueSwitch()
        val request = QueueRequest(target, notifyEnd, entries().getOrNull(target)?.id)
        session.pending = request
        scope.launch(Dispatchers.Main) { switch(request) }
    }
    fun retry(request: QueueRequest) {
        val target = request.resolve()
        if (target >= 0) select(target, request.notifyEnd) else close()
    }
    fun next(automatic: Boolean) = select(currentIndex() + 1, notifyEnd = !automatic)
    LaunchedEffect(session) {
        if (loading) switch(session.pending ?: QueueRequest(index, targetId = video.id))
    }
    LaunchedEffect(detail, videos.size, loading) {
        if (loading || detail == null || !app.prefs.getBoolean("prefetch", true)) return@LaunchedEffect
        for (item in lookAhead(videos, index)) {
            try { cache.get(item) { loadDetail?.invoke(it) ?: app.api.detail(it) } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { break }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val nav = rememberNavController()
        Scaffold(snackbarHost = { SnackbarHost(messages) }) { insets ->
            NavHost(nav, "queue", Modifier.padding(insets),
                enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
                popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None },
            ) {
                composable("queue") { page ->
                    Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                            Tool(Icons.AutoMirrored.Filled.ArrowBack, R.string.haru_go_back, action = close)
                            Text(title.ifBlank { video.title }, Modifier.weight(1f), maxLines = 1,
                                style = MaterialTheme.typography.titleLarge, overflow = TextOverflow.Ellipsis)
                            if (detail != null) Tool(Icons.AutoMirrored.Filled.PlaylistPlay, R.string.account_lists) {
                                showList = !showList
                            }
                        }
                        val current = detail
                        if (current == null) {
                            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                if (loading) CircularProgressIndicator(Modifier.testTag("queue-initial-loading"))
                                else Column(Modifier.verticalScroll(rememberScrollState()),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(stringResource(R.string.queue_load_failed), textAlign = TextAlign.Center)
                                    Spacer(Modifier.height(12.dp))
                                    OutlinedButton({ select(index) }) { Text(stringResource(R.string.haru_retry)) }
                                }
                            }
                            return@Column
                        }
                        VideoPlayer(current, pauseHandle = pause, queueSwitching = loading,
                            queueRepeat = repeatCurrent(),
                            retryQueue = failedTarget?.let { target -> { retry(target) } },
                            onEnded = { if (nav.currentBackStackEntry == page) next(automatic = true) })
                        failedTarget?.let { target ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.queue_load_failed), Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.error)
                                TextButton({ retry(target) }) { Text(stringResource(R.string.haru_retry)) }
                            }
                        }
                        if (showList) {
                            TopLazyColumn(Modifier.weight(1f), state = rememberLazyListState(index)) {
                                itemsIndexed(videos, key = { _, item -> item.id }) { i, item ->
                                    TextButton({ select(i) },
                                        Modifier.fillMaxWidth(), enabled = !loading) {
                                        if (i == index) Icon(Icons.Default.PlayArrow, null)
                                        Text(item.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        } else key(video.site, video.id) {
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 24.dp)) {
                                val info = current.video
                                Row(Modifier.padding(horizontal = 16.dp)) {
                                    ProvideTextStyle(MaterialTheme.typography.titleMedium) {
                                        TranslatedText(info.title, Modifier.weight(1f), video = info)
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Text("${index + 1}/${videos.size}", style = MaterialTheme.typography.labelLarge)
                                }
                                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                    QueueMode.entries.forEachIndexed { i, option ->
                                        SegmentedButton(selected = mode == option, enabled = !loading, onClick = { mode = option },
                                            shape = SegmentedButtonDefaults.itemShape(i, QueueMode.entries.size),
                                            contentPadding = PaddingValues(horizontal = 4.dp)) { Text(stringResource(option.label)) }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
                                    FilledTonalIconButton({ select(index - 1) }, enabled = !loading && index > 0) {
                                        Icon(Icons.Default.SkipPrevious, stringResource(R.string.queue_previous))
                                    }
                                    FilledTonalIconButton({ next(automatic = false) }, enabled = !loading) {
                                        Icon(Icons.Default.SkipNext, stringResource(R.string.queue_next))
                                    }
                                }
                                QueueMetadata(current) { item ->
                                    if (!loading && nav.currentBackStackEntry == page) {
                                        pause.leaveQueueForCollection()
                                        nav.openCollection(item)
                                    }
                                }
                            }
                        }
                    }
                }
                destinations(nav)
            }
        }
    }
    if (verify) VerificationDialog(video.site, { verify = false }, {
        verify = false
        failedTarget?.let { retry(it) }
    })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueMetadata(data: Detail, open: (DiscoveryItem) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        VideoStats(data.video, inQueue = true)
        if (data.description.isNotBlank()) Text(data.description.trim(), Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for ((kind, label) in listOf("category" to R.string.feed_category, "tag" to R.string.feed_tag, "model" to R.string.feed_model)) {
            val items = data.collections.filter { it.kind == kind }
            if (items.isEmpty()) continue
            Text(stringResource(label), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (item in items) {
                    AssistChip(onClick = { open(item) }, label = {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                            TranslatedText(item.title, Modifier.padding(vertical = 6.dp), site = data.video.site, kind = kind)
                        }
                    }, leadingIcon = if (kind == "tag") ({ Text("#") }) else null)
                }
            }
        }
        if (data.uploader.isNotBlank()) Text(stringResource(R.string.vdetail_uploader),
            Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
    }
    UploaderCard(data) { uploader ->
        open(DiscoveryItem(uploader.id, uploader.name, "/members/${uploader.id}/videos/", "channel", uploader.avatar))
    }
}
