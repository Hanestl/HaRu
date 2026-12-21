package com.hanestl.flule34.player

import android.media.AudioManager
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToLong

private fun Player.toggle() {
    if (playbackState == Player.STATE_ENDED) {
        seekTo(0)
        play()
    } else if (playWhenReady) pause() else play()
}

private fun speedLabel(speed: Float) = "${speed}x"

@Composable
internal fun BoxScope.PlayerControls(
    service: PlaybackService, fullscreen: Boolean,
    title: String = "", onBack: (() -> Unit)? = null, starting: Boolean = false,
    onRetry: () -> Unit, toggleFullscreen: () -> Unit,
) {
    val player: Player = service.player
    val context = LocalContext.current
    val prefs = (context.applicationContext as HaruApp).prefs
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var visible by remember(player) { mutableStateOf(!fullscreen) }
    var locked by remember(player) { mutableStateOf(false) }
    var activity by remember(player) { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf<String?>(null) }
    var preview by remember(player) { mutableStateOf<Long?>(null) }
    var dragging by remember(player) { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val boost = remember(player) { TemporarySpeedBoost({ player.playbackParameters.speed }, player::setPlaybackSpeed) }
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    var state by remember(player) { mutableIntStateOf(player.playbackState) }
    var intent by remember(player) { mutableStateOf(player.playWhenReady) }
    var speed by remember(player) { mutableFloatStateOf(player.playbackParameters.speed) }
    var position by remember(player) { mutableLongStateOf(player.currentPosition) }
    var duration by remember(player) { mutableLongStateOf(player.duration.coerceAtLeast(0)) }
    // Recreated controls can attach to an already prepared player. Use its real range immediately.
    var buffered by remember(player) {
        mutableStateOf(mergeBufferedRanges(emptyList(), player.currentPosition, player.bufferedPosition))
    }
    val awake = (playing || (state == Player.STATE_BUFFERING && intent)) && prefs.getBoolean("keepScreenAwake", true)
    val busy = service.recovering || state == Player.STATE_BUFFERING
    val issue = service.issue
    val failed = issue != null

    fun sample() {
        position = player.currentPosition
        duration = player.duration.coerceAtLeast(0)
        buffered = mergeBufferedRanges(buffered, position, player.bufferedPosition)
    }
    fun seek(ms: Long) {
        player.seekTo(ms)
        sample()
        preview = null
        activity++
    }
    DisposableEffect(view, awake) {
        val previous = view.keepScreenOn
        if (awake) view.keepScreenOn = true
        onDispose { if (awake) view.keepScreenOn = previous }
    }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) boost.stop()
        }
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) buffered = emptyList()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || !player.playWhenReady ||
                    player.playbackState == Player.STATE_ENDED || player.playerError != null) boost.stop()
                val wasBuffering = state == Player.STATE_BUFFERING && intent
                if (!wasBuffering && !locked && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
                    visible = true
                }
                playing = player.isPlaying
                intent = player.playWhenReady
                state = player.playbackState
                speed = player.playbackParameters.speed
                sample()
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            boost.stop()
        }
    }
    LaunchedEffect(lifecycle, player, visible) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                sample()
                delay(if (visible) 300L else 1_000L)
            }
        }
    }
    val readyForTimeout = state == Player.STATE_READY && !starting && !busy && menu == null && preview == null && !boost.active
    val autoHide = visible && !failed && !dragging && (locked || readyForTimeout)
    LaunchedEffect(autoHide, activity) {
        if (autoHide) {
            delay(3_000)
            visible = false
        }
    }
    LaunchedEffect(state, failed) {
        if (failed || state == Player.STATE_ENDED) {
            locked = false
            visible = true
        }
    }
    val volumeLabel = stringResource(R.string.player_volume)
    val playLabel = stringResource(R.string.player_play)
    val pauseLabel = stringResource(R.string.player_pause)
    var feedbackTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(feedbackTick, dragging) {
        if (!dragging) {
            delay(650)
            feedback = null
        }
    }
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    val overlay = if (fullscreen) Modifier.fillMaxSize().safeDrawingPadding() else Modifier.fillMaxSize()
    Box(Modifier.fillMaxSize().testTag(if (fullscreen) "fullscreen-gestures" else "inline-gestures")
        .background(if (failed) Color.Black.copy(alpha = .54f) else Color.Transparent)
        .pointerInput(player, locked, failed) {
            detectTapGestures(
                onTap = {
                    visible = locked || !visible
                    activity++
                },
                onDoubleTap = {
                    if (locked) {
                        visible = true
                        activity++
                    } else if (!failed) {
                        player.toggle()
                        visible = false
                        feedback = if (player.playWhenReady) playLabel else pauseLabel
                        feedbackTick++
                    }
                },
                onLongPress = {
                    if (!locked && !failed && player.isPlaying && boost.start()) {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        feedback = null
                        preview = null
                        visible = false
                    }
                },
                onPress = {
                    try { tryAwaitRelease() } finally { boost.stop() }
                },
            )
        }
        .pointerInput(player, locked, failed, audio, boost.active) {
            if (locked || failed || boost.active) return@pointerInput
            lateinit var drag: PlayerDrag
            var start = 0L
            lateinit var volume: VolumeDrag
            val max = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1
            detectDragGestures(
                orientationLock = null,
                shouldAwaitTouchSlop = { true },
                onDragStart = { down, _, _ ->
                    // Include the motion consumed by touch slop, as in DragStartBehavior.down.
                    drag = PlayerDrag(down.position.x, down.position.y, 14.dp.toPx())
                    dragging = true
                    feedback = null
                    start = player.currentPosition
                    volume = VolumeDrag(audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0, max)
                },
                onDrag = { change, _ ->
                    change.consume()
                    drag.update(change.position.x, change.position.y)
                    when (drag.axis) {
                        Axis.Seek -> if (duration > 0) {
                            visible = true
                            preview = dragPosition(start, duration, drag.dx, size.width)
                        }
                        Axis.Volume -> {
                            try {
                                val percent = volume.adjust(drag.dy, size.height) { step ->
                                    audio?.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
                                }
                                feedback = "$volumeLabel $percent%"
                            } catch (_: SecurityException) {
                                // Some device policies disable adjustments from an app.
                            }
                        }
                        null -> Unit
                    }
                },
                onDragEnd = { _ ->
                    if (drag.axis == Axis.Seek) preview?.let {
                        feedback = clock(it) + " / " + clock(duration)
                        seek(it)
                    }
                    dragging = false
                    feedbackTick++
                    activity++
                },
                onDragCancel = { dragging = false; preview = null; feedback = null; activity++ },
            )
        },
    )
    Box(overlay, contentAlignment = Alignment.Center) {
        val hint = preview?.let { clock(it) + " / " + clock(duration) } ?: feedback
        when {
            issue != null -> Column(Modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(issue.playbackMessage(R.string.player_error)), color = Color.White,
                    style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Button(onClick = onRetry) { Text(stringResource(issue.playbackAction(R.string.player_retry))) }
            }
            boost.active -> Box(Modifier.align(BiasAlignment(0f, -.28f))) { BoostIndicator() }
            hint != null -> Text(hint, color = Color.White, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.background(Color.Black.copy(alpha = .64f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp))
        }
        if (delayedPlayerIndicator(busy && !failed && !starting)) {
            CircularProgressIndicator(Modifier.size(34.dp).testTag("player-buffering"), color = Color.White, strokeWidth = 3.dp,
                trackColor = Color.Black.copy(alpha = .26f))
        }
        if (fullscreen && visible && !failed) {
            FilledTonalIconButton(modifier = Modifier.align(Alignment.CenterStart), onClick = {
                locked = !locked
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                activity++
            }) {
                Icon(if (locked) Icons.Default.Lock else Icons.Default.LockOpen,
                    stringResource(if (locked) R.string.player_unlock else R.string.player_lock))
            }
        }
        if ((visible && !locked) || failed) {
            if (fullscreen) {
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(52.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = toggleFullscreen) {
                        Icon(Icons.Default.ArrowBack, stringResource(R.string.player_exit), tint = Color.White)
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(title, Modifier.weight(1f).padding(end = 12.dp), color = Color.White,
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(start = 6.dp, top = 4.dp)) {
                    Icon(Icons.Default.ArrowBack, stringResource(R.string.haru_go_back), tint = Color.White)
                }
            }
        }
        if (visible && !locked && !failed) {
            val pause = intent && state != Player.STATE_ENDED
            val elapsed = preview ?: position
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .68f))))
                .padding(horizontal = if (fullscreen) 18.dp else 6.dp).padding(top = 12.dp, bottom = 3.dp)) {
                Text("${clock(elapsed)} / ${clock(duration)}", Modifier.padding(start = 2.dp),
                    color = Color.White, fontSize = 10.sp, lineHeight = 11.sp, maxLines = 1)
                Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { player.toggle(); activity++ }, modifier = Modifier.size(38.dp, 36.dp)) {
                        Icon(if (pause) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (pause) pauseLabel else playLabel, tint = Color.White)
                    }
                    // Material Slider extends its accessibility bounds 10 dp on each side.
                    PlaybackProgress(Modifier.weight(1f).padding(horizontal = 12.dp), elapsed, duration, buffered, preview != null,
                        onPreview = { preview = it }, onCommit = { preview?.let { seek(it) } })
                    val quality = stringResource(R.string.player_quality)
                    val streams = service.streams
                    val selected = service.selectedQuality
                    if (streams.isNotEmpty()) {
                        ChoiceButton(service.selected?.quality?.takeIf { it.isNotBlank() } ?: quality, quality,
                            menu == "quality", { menu = "quality" }, { menu = null }) {
                            streams.forEach { stream ->
                                ChoiceItem(stream.quality.ifBlank { quality }, selected == stream) {
                                    service.switchTo(stream)
                                    menu = null
                                }
                            }
                        }
                    }
                    ChoiceButton(speedLabel(speed), stringResource(R.string.player_speed), menu == "speed",
                        { menu = "speed" }, { menu = null }) {
                        listOf(.5f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                            ChoiceItem(speedLabel(rate), speed == rate) {
                                player.setPlaybackSpeed(rate)
                                menu = null
                            }
                        }
                    }
                    if (!fullscreen) IconButton(onClick = toggleFullscreen, modifier = Modifier.size(38.dp, 36.dp)) {
                        Icon(Icons.Default.Fullscreen, stringResource(R.string.player_full), tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun BoostIndicator() {
    val animation = rememberInfiniteTransition(label = "boost")
    val step by animation.animateFloat(0f, 3f, infiniteRepeatable(tween(1050, easing = LinearEasing)), label = "arrow")
    Row {
        repeat(3) { index ->
            Icon(Icons.Default.PlayArrow, null, Modifier.size(19.dp),
                tint = Color.White.copy(alpha = if (index == step.toInt()) 1f else .55f))
        }
    }
}

@Composable
private fun PlaybackProgress(
    modifier: Modifier, elapsed: Long, duration: Long, buffered: List<LongRange>, active: Boolean,
    onPreview: (Long) -> Unit, onCommit: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val label = stringResource(R.string.player_seek)
    val total = duration.coerceAtLeast(1).toFloat()
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 10.dp)) {
            val start = Offset(0f, center.y)
            val stroke = (if (active) 5.dp else 3.dp).toPx()
            fun point(time: Long) = Offset(size.width * (time / total).coerceIn(0f, 1f), center.y)
            drawLine(Color.White.copy(alpha = .30f), start, Offset(size.width, center.y), stroke, StrokeCap.Round)
            if (duration > 0) {
                for (range in buffered) {
                    if (range.first < duration) {
                        drawLine(Color.White.copy(alpha = .60f), point(range.first), point(range.last), stroke, StrokeCap.Round)
                    }
                }
                drawLine(accent, start, point(elapsed), stroke, StrokeCap.Round)
                drawCircle(accent, (if (active) 6.5.dp else 5.dp).toPx(), point(elapsed))
            }
        }
        // Retain the native slider hit target, drag handling and accessibility actions.
        Slider(value = elapsed.toFloat().coerceIn(0f, total), onValueChange = { onPreview(it.roundToLong()) },
            onValueChangeFinished = onCommit, valueRange = 0f..total, enabled = duration > 0,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            colors = SliderDefaults.colors(thumbColor = Color.Transparent, activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent, disabledThumbColor = Color.Transparent,
                disabledActiveTrackColor = Color.Transparent, disabledInactiveTrackColor = Color.Transparent))
    }
}

@Composable
private fun ChoiceItem(text: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = onClick,
        leadingIcon = { if (selected) Icon(Icons.Default.Check, null, Modifier.size(17.dp)) else Spacer(Modifier.size(17.dp)) })
}

@Composable
private fun ChoiceButton(
    value: String, label: String, expanded: Boolean, open: () -> Unit, close: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box {
        Box(Modifier.widthIn(min = 42.dp, max = 72.dp).height(36.dp).clickable(onClick = open)
            .semantics { contentDescription = label }.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
            Text(value, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = close, content = content)
    }
}
