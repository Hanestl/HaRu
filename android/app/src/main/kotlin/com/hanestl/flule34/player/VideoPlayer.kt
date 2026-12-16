package com.hanestl.flule34.player

import androidx.compose.ui.platform.testTag
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.os.IBinder
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.media3.common.Player
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.R
import com.hanestl.flule34.storage.RESUME_MIN_MS

internal class PlaybackPauseHandle {
    internal var current: Player? = null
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
            if (field?.video?.id != value?.video?.id) returning = null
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
    onEnded: () -> Unit = {},
) {
    val currentRepeat by androidx.compose.runtime.rememberUpdatedState(queueRepeat)
    val currentEnded by androidx.compose.runtime.rememberUpdatedState(onEnded)
    val canAdvance by rememberUpdatedState(!queueSwitching && retryQueue == null)
    val app = LocalContext.current.applicationContext as HaruApp
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val video = detail.video
    // One queue owns the binding and fullscreen dialog for the entire session.
    val mediaKey = if (queueRepeat == null) video.site to video.id else pauseHandle
    var fullscreen by rememberSaveable(mediaKey) { mutableStateOf(false) }
    var attempt by remember(mediaKey) { mutableIntStateOf(0) }
    val token = remember(lifecycle, mediaKey, attempt) { Any() }
    val latestDetail by rememberUpdatedState(detail)
    var bound by remember(token) { mutableStateOf<PlaybackService?>(null) }
    var disconnected by remember(token) { mutableStateOf(false) }
    val available = bound != null || detail.streams.any { it.url.isNotBlank() }
    if (available) {
        bound?.let { service -> SideEffect { service.updateDetail(token, detail) } }
        DisposableEffect(token) {
            var disposed = false
            val observer = object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && currentRepeat == false) currentEnded()
                }
            }
            fun releaseQueue() {
                if (queueRepeat == null) return
                bound?.player?.removeListener(observer)
                pauseHandle?.selectQueueItem = null
            }
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    if (disposed) return
                    val service = (binder as PlaybackService.LocalBinder).service
                    val item = pauseHandle?.queueDetail ?: latestDetail
                    service.attach(token, item, lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                        currentRepeat, pauseHandle?.takeQueueReturn(), queueHandle = pauseHandle)
                    bound = service
                    if (currentRepeat != null) {
                        service.player.addListener(observer)
                        pauseHandle?.selectQueueItem = { item, repeat -> service.selectQueueItem(token, item, repeat) }
                        // An episode may have ended between the two Activity bindings.
                        if (canAdvance && service.player.playbackState == Player.STATE_ENDED) {
                            observer.onPlaybackStateChanged(Player.STATE_ENDED)
                        }
                    }
                    disconnected = false
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    releaseQueue()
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
                releaseQueue()
                val changing = activity?.isChangingConfigurations == true
                // The separate current-player effect may already have been disposed.
                if (changing && queueRepeat != null) bound?.let { pauseHandle?.saveQueuePosition(it.player) }
                bound?.detach(token, changing)
                if (connected) app.unbindService(connection)
            }
        }
    }
    val content: @Composable BoxScope.() -> Unit = {
        val service = bound
        when {
            queueSwitching -> {
                if (available && !disconnected && service != null) VideoSurface(service)
                Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .26f))
                    .testTag("queue-switching"), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White)
                }
            }
            !available -> Text(stringResource(R.string.player_no_source), color = Color.White)
            disconnected -> Button(onClick = { attempt++ }) { Text(stringResource(R.string.player_retry)) }
            service == null -> CircularProgressIndicator(Modifier.size(32.dp))
            else -> {
                VideoSurface(service)
                PlayerControls(service, fullscreen, video.title, onBack) { fullscreen = !fullscreen }
            }
        }
        if (fullscreen && retryQueue != null && !queueSwitching) {
            Surface(shape = MaterialTheme.shapes.medium) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.queue_load_failed), Modifier.weight(1f, fill = false))
                    TextButton(retryQueue, Modifier.testTag("queue-fullscreen-retry")) {
                        Text(stringResource(R.string.haru_retry))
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
    val viewport = if (collapse == null) modifier else modifier
        .testTag("detail-player-viewport").clipToBounds()
        .layout { measurable, constraints ->
            // Move the full-size surface; resizing the decoder or controls on each drag causes jitter.
            val child = measurable.measure(constraints)
            val hidden = collapse.hiddenPx.roundToInt().coerceIn(0, child.height)
            layout(child.width, child.height - hidden) { child.placeRelative(0, -hidden) }
        }
        .onSizeChanged { collapse.resize(it.height.toFloat()) }
    Box(viewport.fillMaxWidth().aspectRatio(16f / 9).background(Color.Black), Alignment.Center) {
        if (!fullscreen) content()
    }
    if (fullscreen) {
        DisposableEffect(activity) {
            val original = activity?.requestedOrientation
            if (useLandscapeFullscreen(app.prefs.playbackString("fullscreenOrientation"))) {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            onDispose {
                if (activity != null && original != null) activity.requestedOrientation = original
            }
        }
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val view = LocalView.current
            DisposableEffect(view) {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (window != null) {
                    window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                    WindowCompat.getInsetsController(window, view).apply {
                        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        hide(WindowInsetsCompat.Type.systemBars())
                    }
                }
                onDispose { }
            }
            Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center, content = content)
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(service: PlaybackService) {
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
        update = { it.player = service.player },
        onRelease = { it.player = null },
    )
}
