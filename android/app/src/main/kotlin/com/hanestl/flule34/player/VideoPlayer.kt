package com.hanestl.flule34.player

import androidx.compose.ui.platform.testTag
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.os.IBinder
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.hanestl.flule34.VideoCoverImage
import com.hanestl.flule34.account.VerificationDialog
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.PageSnapshots
import com.hanestl.flule34.Video
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.R
import com.hanestl.flule34.storage.RESUME_MIN_MS
import com.hanestl.flule34.storage.storageId

internal class PlaybackPauseHandle {
    internal var current: Player? = null
    internal var boundQueueService: PlaybackService? by mutableStateOf(null)
    internal var selectQueueItem: ((Detail, Boolean) -> Unit)? = null
    internal var quickSkipPending = false
        private set

    // A manual Next starts a new play request even when the outgoing item is paused.
    // Only a subsequent change of intent during the pending request can override it.
    private var switchPlayWhenReady: Boolean? = null
    internal val pausedDuringSwitch get() = switchPlayWhenReady == false

    internal fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (switchPlayWhenReady != null) switchPlayWhenReady = playWhenReady
    }

    fun beginQueueSwitch() {
        switchPlayWhenReady = true
        // The old source can keep playing during pagination and detail loading.
        quickSkipPending = current?.let {
            it.playbackState != Player.STATE_ENDED && it.currentPosition < RESUME_MIN_MS
        } == true
    }

    fun endQueueSwitch() {
        quickSkipPending = false
        switchPlayWhenReady = null
    }

    // A selection can finish before the initial service connection or its next UI frame.
    internal var queueDetail: Detail? = null
        set(value) {
            if (field?.video?.storageId != value?.video?.storageId) returning = null
            field = value
        }
    private var returning: QueueReturn? = null
    fun pause() { current?.pause() }

    fun replayQueueItem() {
        val player = current ?: return
        val play = !pausedDuringSwitch
        player.seekTo(0L)
        if (play) player.play()
    }

    fun leaveQueueForCollection() {
        val player = current ?: return
        saveQueuePosition(player)
        player.pause()
    }

    fun saveQueuePosition(player: Player) {
        returning = QueueReturn(player.currentPosition, player.playWhenReady && player.playbackState != Player.STATE_ENDED)
    }

    fun takeQueueReturn(): QueueReturn? = returning.also { returning = null }
}

@Composable
internal fun VideoPlayer(
    detail: Detail, modifier: Modifier = Modifier, collapse: PlayerCollapseState? = null,
    queueRepeat: Boolean? = null, onBack: (() -> Unit)? = null, pauseHandle: PlaybackPauseHandle? = null,
    queueSwitching: Boolean = false,
    retryQueue: (() -> Unit)? = null,
    queueIssue: LoadIssue = LoadIssue.GENERIC,
    fullscreenState: MutableState<Boolean>? = null,
    currentDetail: ((Detail) -> Boolean)? = null,
    onEnded: () -> Unit = {},
) {
    val currentRepeat by androidx.compose.runtime.rememberUpdatedState(queueRepeat)
    val currentEnded by androidx.compose.runtime.rememberUpdatedState(onEnded)
    val canAdvance by rememberUpdatedState(!queueSwitching && retryQueue == null)
    val app = LocalContext.current.applicationContext as HaruApp
    val activity = LocalActivity.current
    // A popped NavBackStackEntry stops before onDispose. Its state cannot tell us
    // whether we returned to the list or actually backgrounded the app.
    val entry = LocalLifecycleOwner.current.lifecycle
    val lifecycle = if (queueRepeat == null && onBack != null) {
        (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle ?: entry
    } else entry
    val video = detail.video
    // A queue keeps one binding and one surface, even when the site or item changes.
    val mediaKey = if (queueRepeat == null) video.site to video.id else pauseHandle
    val screen: MutableState<Boolean> = fullscreenState ?: rememberSaveable(mediaKey) { mutableStateOf(false) }
    var fullscreen by screen
    var attempt by remember(mediaKey) { mutableIntStateOf(0) }
    val token = remember(lifecycle, mediaKey, attempt) { Any() }
    val latestDetail by rememberUpdatedState(detail)
    var bound by remember(token) { mutableStateOf<PlaybackService?>(null) }
    var disconnected by remember(token) { mutableStateOf(false) }
    var renderedRevision by remember(token) { mutableLongStateOf(-1L) }
    val entryTime = LocalPlayerStartupTime.current
    val initialTime = remember(token) { if (attempt == 0) entryTime else null }
    // Draw a short veil only over the new inline bounds. Never animate layout or the Surface.
    val returnVeil = remember(token) { Animatable(if (fullscreen) .24f else 0f) }
    LaunchedEffect(fullscreen, token) {
        if (fullscreen) returnVeil.snapTo(.24f) else if (returnVeil.value != 0f) {
            returnVeil.animateTo(0f, tween(180))
        }
    }
    val standalone = queueRepeat == null && onBack != null
    val available = bound != null || detail.streams.any { it.url.isNotBlank() }
    if (available) {
        bound?.let { service -> SideEffect { service.updateDetail(token, detail) } }
        DisposableEffect(token) {
            var disposed = false
            fun markAudioReady(player: Player) {
                // An audio-only file has no frame, including when rebinding a prepared player.
                if (!disposed && player.playbackState == Player.STATE_READY &&
                    !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
                    bound?.let { renderedRevision = it.sourceRevision }
                }
            }
            val observer = object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!disposed) bound?.let { renderedRevision = it.sourceRevision }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && currentRepeat == false) currentEnded()
                }

                override fun onEvents(player: Player, events: Player.Events) = markAudioReady(player)
            }
            fun releaseObserver() {
                bound?.player?.removeListener(observer)
                if (queueRepeat != null) pauseHandle?.selectQueueItem = null
            }
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (disposed) return
                    val service = (binder as PlaybackService.LocalBinder).service
                    val item = pauseHandle?.queueDetail ?: latestDetail
                    service.attach(token, item, lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                        currentRepeat, pauseHandle?.takeQueueReturn(), queueHandle = pauseHandle)
                    bound = service
                    service.player.addListener(observer)
                    markAudioReady(service.player)
                    if (currentRepeat != null) {
                        pauseHandle?.selectQueueItem = { item, repeat -> service.selectQueueItem(token, item, repeat) }
                        // An episode may have ended between the two Activity bindings.
                        if (canAdvance && service.player.playbackState == Player.STATE_ENDED) {
                            observer.onPlaybackStateChanged(Player.STATE_ENDED)
                        }
                    }
                    disconnected = false
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    releaseObserver()
                    renderedRevision = -1L
                    bound = null
                    disconnected = true
                }

                override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
                override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
            }
            val lifecycleObserver = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> bound?.visibility(token, true)
                    Lifecycle.Event.ON_STOP -> bound?.visibility(token, false)
                    else -> Unit
                }
            }
            lifecycle.addObserver(lifecycleObserver)
            val intent = Intent(app, PlaybackService::class.java).setAction(PlaybackService.LOCAL_ACTION)
            val connected = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!connected) disconnected = true
            onDispose {
                disposed = true
                lifecycle.removeObserver(lifecycleObserver)
                releaseObserver()
                val changing = activity?.isChangingConfigurations == true
                // The separate current-player effect may already have been disposed.
                if (changing && queueRepeat != null) bound?.let { pauseHandle?.saveQueuePosition(it.player) }
                val held = connected && !changing && queueRepeat == null && onBack != null &&
                    bound?.holdForReturn(token, lifecycle, currentDetail ?: app.api::isFreshDetail) {
                        app.unbindService(connection)
                    } == true
                if (!held) {
                    bound?.detach(token, changing)
                    if (connected) app.unbindService(connection)
                }
            }
        }
    }
    val content: @Composable BoxScope.() -> Unit = {
        val service = bound
        // Allocate the output surface in parallel with binding. READY alone does not mean
        // the new surface has received a decoded frame yet.
        if (available && !disconnected) VideoSurface(service)
        val starting = available && !disconnected && !queueSwitching && service?.error != true &&
            (service == null || renderedRevision != service.sourceRevision)
        if (starting) {
            val initial = renderedRevision < 0L
            if (standalone || queueRepeat != null) StartupCover(video)
            if (delayedPlayerIndicator(true, if (initial) initialTime else null)) {
                CircularProgressIndicator(Modifier.size(32.dp).testTag("player-starting-spinner"), color = Color.White)
            }
        }
        if (!fullscreen) Spacer(Modifier.matchParentSize().drawBehind {
            val veil = returnVeil.value
            if (veil > 0f) drawRect(Color.Black, alpha = veil)
        })
        var verify by remember(service, video.storageId, service?.sourceRevision) { mutableStateOf(false) }
        if (verify && service?.issue == LoadIssue.VERIFY) {
            VerificationDialog(video.site, { verify = false }, {
                verify = false
                if (bound === service && service.issue == LoadIssue.VERIFY) service.recover(manual = true)
            })
        }
        when {
            queueSwitching -> {
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .26f))
                    .testTag("queue-switching"), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White)
                }
            }
            !available -> Text(stringResource(R.string.player_no_source), color = Color.White)
            disconnected -> Button(onClick = { attempt++ }) { Text(stringResource(R.string.player_retry)) }
            service == null -> Unit
            // Only the controls reset (visibility, menu and lock), never the video surface.
            else -> key(fullscreen) {
                PlayerControls(service, fullscreen, video.title, onBack, starting, onRetry = {
                    if (service.issue == LoadIssue.VERIFY) verify = true else service.recover(manual = true)
                }) { fullscreen = !fullscreen }
            }
        }
        if (fullscreen && retryQueue != null && !queueSwitching) {
            val placement = if (service?.error == true) Alignment.BottomCenter else Alignment.Center
            Surface(Modifier.align(placement).safeDrawingPadding(), shape = MaterialTheme.shapes.medium) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(queueIssue.playbackMessage(R.string.queue_load_failed)), Modifier.weight(1f, fill = false))
                    TextButton(retryQueue, Modifier.testTag("queue-fullscreen-retry")) {
                        Text(stringResource(queueIssue.playbackAction(R.string.haru_retry)))
                    }
                }
            }
        }
        if (!available || disconnected || service == null) {
            val back = if (fullscreen) ({ fullscreen = false }) else onBack
            if (back != null) IconButton(back, Modifier.align(Alignment.TopStart).displayCutoutPadding()) {
                Icon(Icons.Default.ArrowBack, stringResource(if (fullscreen) R.string.player_exit else R.string.haru_go_back), tint = Color.White)
            }
        }
    }
    val service = bound
    if (pauseHandle != null && service != null) {
        DisposableEffect(pauseHandle, service) {
            pauseHandle.current = service.player
            onDispose { pauseHandle.current = null }
        }
    }
    if (queueRepeat != null && service != null) {
        val player = service.player
        androidx.compose.runtime.SideEffect {
            player.repeatMode = if (queueRepeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        }
    }
    if (collapse != null) {
        val eligible = !disconnected && service != null && !service.error && !service.recovering
        DisposableEffect(service, eligible, fullscreen, collapse) {
            val player = service?.player
            fun update() {
                val paused = eligible && player != null && !player.playWhenReady &&
                    player.playbackState == Player.STATE_READY
                collapse.updatePlayback(paused, fullscreen)
            }
            val observer = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = update()
            }
            player?.addListener(observer)
            update()
            onDispose { player?.removeListener(observer) }
        }
    }
    // Never change the composition slot of AndroidView. Moving it to a second Dialog releases
    // the previous Surface before a replacement has a frame (especially visible when paused).
    val viewport = when {
        fullscreen -> modifier.fillMaxSize()
        collapse == null -> modifier.fillMaxWidth().aspectRatio(16f / 9)
        else -> modifier.testTag("detail-player-viewport").clipToBounds()
            .layout { measurable, constraints ->
                // Move the full-size surface; resizing the decoder or controls on each drag causes jitter.
                val child = measurable.measure(constraints)
                val hidden = collapse.hiddenPx.roundToInt().coerceIn(0, child.height)
                layout(child.width, child.height - hidden) { child.placeRelative(0, -hidden) }
            }
            .onSizeChanged { collapse.resize(it.height.toFloat()) }
            .fillMaxWidth().aspectRatio(16f / 9)
    }
    Box(viewport.background(Color.Black), Alignment.Center, content = content)
    BackHandler(fullscreen) { fullscreen = false }
    if (fullscreen) {
        com.hanestl.flule34.ImmersiveMediaViewport()
        val view = LocalView.current
        val focus = LocalFocusManager.current
        val window = (view.parent as? DialogWindowProvider)?.window ?: activity?.window
        DisposableEffect(activity, view, window) {
            focus.clearFocus(force = true)
            val orientation = activity?.requestedOrientation
            val landscape = useLandscapeFullscreen(app.prefs.playbackString("fullscreenOrientation"))
            val bars = window?.let { WindowCompat.getInsetsController(it, view) }
            val behavior = bars?.systemBarsBehavior
            val previous = ViewCompat.getRootWindowInsets(view)
            val visibleBars = listOf(WindowInsetsCompat.Type.statusBars(), WindowInsetsCompat.Type.navigationBars())
                .filter { previous?.isVisible(it) != false }.fold(0) { mask, type -> mask or type }
            bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.systemBars())
            if (landscape) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose {
                if (behavior != null) bars.systemBarsBehavior = behavior
                if (visibleBars != 0) bars?.show(visibleBars)
                if (landscape && orientation != null) activity.requestedOrientation = orientation
            }
        }
    }
}

// Downloads can be embedded in a clipped library pager. Keep a single window for the entire
// viewing session, not a separate window recreated on every fullscreen transition.
@Composable
internal fun LocalVideoDialog(detail: Detail, onDismiss: () -> Unit) {
    val full = rememberSaveable(detail.video.storageId) { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (full.value) full.value = false else onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        com.hanestl.flule34.MediaDialogWindow()
        Surface(Modifier.fillMaxSize()) {
            Column(if (full.value) Modifier.fillMaxSize() else Modifier.fillMaxSize().safeDrawingPadding()) {
                if (!full.value) Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, stringResource(android.R.string.cancel))
                    }
                    Text(detail.video.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                VideoPlayer(detail, fullscreenState = full)
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(service: PlaybackService?) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                isFocusable = false
                isClickable = false
                setEnableComposeSurfaceSyncWorkaround(true)
            }
        },
        onReset = null,
        update = { it.player = service?.player },
        onRelease = { it.player = null },
    )
}

internal val LocalPlayerStartupTime = staticCompositionLocalOf<Long?> { null }

@Composable
internal fun delayedPlayerIndicator(waiting: Boolean, startedAt: Long? = null): Boolean {
    val remaining = remember(waiting, startedAt) {
        val elapsed = startedAt?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) } ?: 0L
        (350L - elapsed).coerceAtLeast(0L)
    }
    var show by remember(waiting, startedAt) { mutableStateOf(waiting && remaining == 0L) }
    if (waiting && !show) LaunchedEffect(startedAt) {
        kotlinx.coroutines.delay(remaining)
        show = true
    }
    return show
}

@Composable
private fun BoxScope.StartupCover(video: Video) {
    val card = remember(video) { PageSnapshots.fillMissing(video) }
    Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceVariant).testTag("player-starting")) {
        VideoCoverImage(card, Modifier.matchParentSize(), cacheOnly = true)
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .38f)))
    }
}
