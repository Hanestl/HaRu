package com.hanestl.flule34.account

import androidx.core.content.edit
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import com.hanestl.flule34.player.PreloadNext
import com.hanestl.flule34.player.playbackAction
import com.hanestl.flule34.player.playbackMessage
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

// Custom (e.g. local test) details live only in this queue. Production always goes through
// the API’s TTL and session checks; this list must never retain account-scoped stream headers.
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

internal data class QueueRequest(
    val index: Int, val notifyEnd: Boolean = false, val targetId: String? = null,
    val move: QueueMove = QueueMove.PICK, val fromId: String? = null,
)

internal data class QueueFailure(val request: QueueRequest, val issue: LoadIssue, val site: Site)

// The library destination owns one live queue. Only the shelf slot is saved in a Bundle;
// the active detail (including signed streams), cursor and pending selection stay in memory.
internal class QueueSession(start: Video, val local: LocalQueue? = null, val filteredVideos: List<Video>? = null) {
    var shelf: QueueShelf? = null
    var current by mutableStateOf(start)
    var detail by mutableStateOf<Detail?>(null)
    var pending: QueueRequest? = null
    var failure by mutableStateOf<QueueFailure?>(null)
    var appendIssue by mutableStateOf<LoadIssue?>(null)
    val canAdvance get() = pending == null && failure == null
    val pause = PlaybackPauseHandle()
    val traversal = QueueTraversal()
}

private class QueueStore : ViewModel() {
    var active: PlaylistQueue? = null
}

internal class PlaylistQueue(val slot: String, val key: ShelfKey? = null) {
    var session by mutableStateOf<QueueSession?>(null)
        private set

    fun open(video: Video, filteredVideos: List<Video>? = null) {
        session = QueueSession(video, filteredVideos = filteredVideos)
    }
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
    modePrefs: android.content.SharedPreferences? = app().prefs,
    destinations: NavGraphBuilder.(NavHostController) -> Unit = { videoDestinations(it) },
) {
    val app = app()
    var mode by rememberSaveable {
        mutableStateOf(QueueMode.restore(modePrefs?.getString(QueueMode.KEY, null)))
    }
    val cache = remember { QueueDetails() }
    val detail = session.detail
    var loading by remember(session) { mutableStateOf(session.pending != null || detail == null && session.failure == null) }
    val failure = session.failure
    val failedTarget = failure?.request
    val issue = failure?.issue ?: LoadIssue.GENERIC
    val messages = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val lastMessage = stringResource(R.string.queue_last)
    val unavailable = stringResource(R.string.local_queue_unavailable)
    // A failed read never opens a browser. Remember which explicit action requested it.
    var verify by remember(session) { mutableStateOf<Pair<Site, QueueFailure?>?>(null) }
    val local = session.local
    val fullscreen = rememberSaveable { mutableStateOf(false) }
    // Only unfiltered queues are backed by live shelf pages. Their caller may not
    // recompose between successive page loads while the activity is stopped.
    val latestVideos by rememberUpdatedState(videos)
    val latestEnd by rememberUpdatedState(end)
    fun entries() = local?.videos ?: queuePages?.content?.videos ?: latestVideos
    fun complete() = queuePages?.end ?: latestEnd
    val invalid by VideoAvailability.invalid.collectAsState()
    val order = session.traversal
    fun repeatCurrent() = mode == QueueMode.ONE || (mode.advances && complete() && entries().size == 1)
    // Read from the live session in player callbacks: two background advances may have no UI frame between them.
    fun currentIndex() = entries().indexOfFirst { it.storageId == session.current.storageId }
    fun QueueRequest.resolve() = targetId?.let { id -> entries().indexOfFirst { it.storageId == id } } ?: index
    val index = currentIndex()
    val queue = entries()
    val video = queue.getOrNull(index)
    if (video == null) {
        LaunchedEffect(session) { close() }
        return
    }
    val pause = session.pause
    // Both producers run on Main. Sharing the result (not merely a lock) also coalesces failures.
    var inFlight by remember(session) { mutableStateOf<CompletableDeferred<Unit>?>(null) }

    val latestAppend by rememberUpdatedState(loadMore)
    suspend fun appendPage(expected: Int) {
        if (complete() || entries().size != expected) return
        inFlight?.let { return it.await() }
        val result = CompletableDeferred<Unit>()
        inFlight = result
        session.appendIssue = null
        try {
            latestAppend()
            if (queuePages == null) withTimeoutOrNull(10_000) {
                snapshotFlow { latestVideos.size > expected || latestEnd }.first { it }
            }
            check(complete() || entries().size > expected) { "Playlist pagination stalled" }
            result.complete(Unit)
        } catch (e: Throwable) {
            result.completeExceptionally(e)
            throw e
        } finally { inFlight = null }
    }
    fun requestPage() {
        if (inFlight != null || complete() || session.appendIssue != null) return
        val expected = entries().size
        scope.launch {
            try { appendPage(expected) } catch (e: CancellationException) { throw e }
            catch (e: Exception) { session.appendIssue = e.loadIssue() }
        }
    }

    suspend fun switch(request: QueueRequest) {
        var target = request.resolve()
        val backwards = request.move == QueueMove.BACK
        val origin = request.fromId?.takeUnless { mode == QueueMode.RANDOM } ?: session.current.storageId
        val tried = mutableSetOf<String>()
        if (request.move == QueueMove.FORWARD && mode == QueueMode.RANDOM && request.fromId != null) {
            tried.add(request.fromId)
        }
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val items = entries()
                val excluded = VideoAvailability.invalid.value.let { if (tried.isEmpty()) it else it + tried }
                if (target !in items.indices || items[target].storageId in excluded) {
                    val anchor = items.indexOfFirst { it.storageId == origin }
                    val step = order.step(items, anchor, mode, complete(), excluded, backwards)
                    when (step) {
                        QueueStep.Append -> {
                            session.pending = request.copy(index = items.size, targetId = null)
                            val pageIssue = session.appendIssue
                            if (pageIssue != null) {
                                session.failure = QueueFailure(checkNotNull(session.pending), pageIssue, video.site)
                                return
                            }
                            appendPage(items.size)
                            target = -1
                            continue
                        }
                        QueueStep.End -> {
                            if (request.notifyEnd || session.detail != null && tried.isNotEmpty()) {
                                val msg = if (tried.isEmpty()) lastMessage else unavailable
                                scope.launch { messages.showSnackbar(msg) }
                            }
                            return
                        }
                        is QueueStep.Select -> target = step.index
                    }
                }
                val item = items.getOrNull(target) ?: return
                session.pending = request.copy(index = target, targetId = item.storageId)
                if (item.storageId == session.current.storageId && session.detail != null) {
                    pause.replayQueueItem()
                    return
                }
                val loaded = queueDetail(item, { VideoAvailability.invalid.value }) {
                    if (loadDetail != null) cache.get(it, loadDetail) else app.api.detail(it)
                }
                if (loaded == null) {
                    tried.add(item.storageId)
                    target = -1
                    continue
                }
                pause.queueDetail = loaded
                pause.selectQueueItem?.invoke(loaded, repeatCurrent())
                if (mode == QueueMode.RANDOM) {
                    order.played(session.current.takeIf { session.detail != null }, item, request.move)
                }
                session.detail = loaded
                session.current = item
                return
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val pending = session.pending ?: request
            val site = entries().getOrNull(pending.resolve())?.site ?: video.site
            session.failure = QueueFailure(pending, e.loadIssue(), site)
        } finally {
            if (currentCoroutineContext().isActive) {
                session.pending = null
                pause.endQueueSwitch()
            }
            loading = false
        }
    }
    fun select(request: QueueRequest) {
        if (loading) return
        messages.currentSnackbarData?.dismiss()
        if (request.move == QueueMove.PICK && request.resolve() == currentIndex() && session.detail != null) return
        session.failure = null
        loading = true
        pause.beginQueueSwitch()
        session.pending = request
        scope.launch(Dispatchers.Main) { switch(request) }
    }
    fun retry(request: QueueRequest, verified: Boolean = false) {
        val failed = session.failure?.takeIf { it.request == request } ?: return
        if (!verified && failed.issue == LoadIssue.VERIFY) {
            verify = failed.site to failed
            return
        }
        if (request.targetId == null) session.appendIssue = null
        select(request)
    }
    fun appendOrVerify() {
        if (session.appendIssue == LoadIssue.VERIFY) verify = video.site to null else {
            session.appendIssue = null
            requestPage()
        }
    }
    fun pick(at: Int) = select(QueueRequest(at, targetId = entries().getOrNull(at)?.storageId))
    fun next(automatic: Boolean) {
        // The outgoing item can end before the failed selection has even recomposed.
        if (automatic && (!session.canAdvance || verify != null)) return
        if (automatic && !mode.advances) {
            if (mode == QueueMode.STOP) pause.pause()
            return
        }
        val failed = session.failure?.request?.targetId?.takeIf { !automatic }
        select(QueueRequest(-1, notifyEnd = !automatic, move = QueueMove.FORWARD, fromId = failed))
    }
    fun setMode(newMode: QueueMode) {
        if (mode == newMode || loading) return
        order.reset()
        mode = newMode
        modePrefs?.edit { putString(QueueMode.KEY, newMode.name) }
    }
    LaunchedEffect(session) {
        if (loading) switch(session.pending ?: QueueRequest(index, targetId = video.storageId))
    }
    Dialog(onDismissRequest = { if (fullscreen.value) fullscreen.value = false else close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MediaDialogWindow()
        val nav = rememberNavController()
        MediaScaffold(snackbarHost = { SnackbarHost(messages) }) { insets ->
            NavHost(nav, "queue", Modifier.padding(insets).consumeWindowInsets(insets),
                enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
                popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None },
            ) {
                composable("queue") { page ->
                    val preload = if (loading || failedTarget != null || detail == null) null
                        else order.preload(queue, index, mode, complete(), invalid)
                    // A custom detail source (e.g. an offline queue) must never trigger site traffic.
                    PreloadNext(pause, detail, preload.takeIf { loadDetail == null }, loading, mode)
                    Column(Modifier.fillMaxSize()) {
                        if (!fullscreen.value) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 16.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Tool(Icons.AutoMirrored.Filled.ArrowBack, R.string.haru_go_back, action = close)
                                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                    if (title.isNotBlank() && title != video.title) {
                                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    ProvideTextStyle(MaterialTheme.typography.titleMedium) {
                                        val info = detail?.video ?: video
                                        TranslatedText(info.title, maxLines = 1, video = info)
                                    }
                                }
                                Text("${index + 1}/${queue.size}", Modifier.padding(start = 8.dp),
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        val current = detail
                        if (current == null) {
                            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                if (loading) CircularProgressIndicator(Modifier.testTag("queue-initial-loading"))
                                else Column(Modifier.verticalScroll(rememberScrollState()),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    val exhausted = failedTarget == null
                                    Text(if (exhausted) unavailable else stringResource(issue.playbackMessage(R.string.queue_load_failed)),
                                        textAlign = TextAlign.Center)
                                    Spacer(Modifier.height(12.dp))
                                    if (failedTarget != null) OutlinedButton({ retry(failedTarget) }) {
                                        Text(stringResource(issue.playbackAction(R.string.haru_retry)))
                                    }
                                    if (failedTarget?.targetId != null && queue.size > 1) {
                                        TextButton({ next(automatic = false) }) { Text(stringResource(R.string.queue_next)) }
                                    }
                                }
                            }
                            return@Column
                        }
                        QueueWorkspace(fullscreen.value, player = {
                            VideoPlayer(current, pauseHandle = pause, queueSwitching = loading, fullscreenState = fullscreen,
                                queueRepeat = repeatCurrent(), queueIssue = issue,
                                retryQueue = failedTarget?.let { target -> { retry(target) } },
                                onEnded = { if (nav.currentBackStackEntry == page) next(automatic = true) })
                        }) {
                            QueuePanel(queue, index, invalid, mode, loading,
                                hasPrevious = order.step(queue, index, mode, complete(), invalid, backwards = true) is QueueStep.Select,
                                onMode = ::setMode, onPrevious = { select(QueueRequest(-1, move = QueueMove.BACK)) },
                                onNext = { next(automatic = false) }, onSelect = ::pick,
                                retry = failedTarget?.let { request -> { retry(request) } },
                                onAppend = if (complete() || failedTarget?.let { it.targetId == null } == true) null
                                    else ::requestPage, onAppendRetry = ::appendOrVerify,
                                appendIssue = session.appendIssue, retryIssue = issue,
                            ) {
                                key(video.site, video.id) {
                                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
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
                    }
                }
                destinations(nav)
            }
        }
    }
    verify?.let { (site, requested) ->
        VerificationDialog(site, { verify = null }, {
            verify = null
            if (requested != null) {
                if (session.failure === requested) retry(requested.request, verified = true)
            } else if (session.appendIssue == LoadIssue.VERIFY) {
                session.appendIssue = null
                requestPage()
            }
        })
    }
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
