package com.hanestl.flule34.player

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import com.hanestl.flule34.storage.LocalStore
import com.hanestl.flule34.storage.RESUME_MIN_MS
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import android.os.Binder
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.commitChanges
import com.hanestl.flule34.localizedContext
import com.hanestl.flule34.R
import com.hanestl.flule34.Stream
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Serialize final writes across service recreation, including the next resume read.
private val historyScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private val historyLock = Mutex()

internal suspend fun disablePlaybackHistory(prefs: SharedPreferences, store: LocalStore) =
    withContext(NonCancellable + Dispatchers.IO) {
        historyLock.withLock {
            val key = "rememberPlaybackProgress"
            val enabled = prefs.getBoolean(key, true)
            try {
                check(prefs.commitChanges { it.putBoolean(key, false) })
                store.clearHistory()
            } catch (e: Exception) {
                prefs.edit(commit = true) { putBoolean(key, enabled) }
                throw e
            }
        }
    }

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@PlaybackService
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loadPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val response = loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException
            // A gone URL needs a fresh source, not another request to the same address.
            if (response?.responseCode == 410) return C.TIME_UNSET
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }
    private val app get() = application as HaruApp
    private val prefs get() = app.prefs
    private val rememberProgress get() = prefs.getBoolean("rememberPlaybackProgress", true)
    private lateinit var session: MediaSession
    internal lateinit var player: ExoPlayer
        private set
    private var owner: Any? = null
    private var detail: Detail? = null
    private var queueItem = false
    private var queueHandle: PlaybackPauseHandle? = null
    private var load: Job? = null
    private var awaitingPosition = false
    private var orphanCleanup: Job? = null
    private val failed = mutableSetOf<String>()
    private var retries = 0
    private var startingPosition = 0L
    private var preparing = false
    private var visible = true
    private val canPlay get() = visible || prefs.getBoolean("background", true)
    internal var streams by mutableStateOf<List<Stream>>(emptyList())
        private set
    internal var selected by mutableStateOf<Stream?>(null)
        private set
    internal var recovering by mutableStateOf(false)
        private set
    internal var error by mutableStateOf(false)
        private set

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) persist()
            else if (!canPlay) player.pause()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) preparing = false
            if (playbackState == Player.STATE_ENDED) persist()
        }

        override fun onPlayerError(error: PlaybackException) {
            recover(manual = false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(45_000, 180_000, 1_500, 8_000).build()
        player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(listener)
        val builder = MediaSession.Builder(this, player)
        packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            builder.setSessionActivity(PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        session = builder.build()
        addSession(session)
        scope.launch {
            while (isActive) {
                delay(5_000)
                if (player.isPlaying) persist()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        val standard = super.onBind(intent)
        return if (intent?.action == LOCAL_ACTION) LocalBinder() else standard
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    // Only the current screen can publish fresh candidates. Keep the prepared source, position,
    // play intent and any pending recovery intact until a switch or a playback error.
    internal fun updateDetail(token: Any, item: Detail): Boolean {
        val old = detail ?: return false
        if (owner !== token || old.video.site != item.video.site || old.video.id != item.video.id) return false
        if (old === item) return true
        if (old.streams != item.streams) {
            val candidates = item.streams.filter { it.url.isNotBlank() }
            if (candidates.isNotEmpty()) streams = candidates
        }
        detail = item
        return true
    }

    // The queue retains one binding across episodes, even while its window is stopped.
    internal fun selectQueueItem(token: Any, item: Detail, repeat: Boolean) {
        if (owner === token) attach(token, item, visible, repeat, queueHandle = queueHandle)
    }

    internal fun attach(token: Any, item: Detail, isVisible: Boolean, queueRepeat: Boolean? = null,
                        returning: QueueReturn? = null, queueHandle: PlaybackPauseHandle? = null) {
        orphanCleanup?.cancel()
        orphanCleanup = null
        owner = token
        visible = isVisible
        if (selected != null && updateDetail(token, item)) {
            this.queueHandle = queueHandle
            if (!canPlay) player.pause()
            return
        }
        persist()
        load?.cancel()
        detail = null
        player.stop()
        player.clearMediaItems()
        detail = item
        queueItem = queueRepeat != null
        this.queueHandle = queueHandle
        streams = item.streams.filter { it.url.isNotBlank() }
        failed.clear()
        retries = 0
        error = streams.isEmpty()
        recovering = false
        selected = chooseStream(streams, quality())
        awaitingPosition = selected != null
        if (!awaitingPosition) return
        player.repeatMode = if (queueRepeat ?: prefs.getBoolean("loop", true)) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.setPlaybackSpeed(prefs.getFloat("speed", 1f).coerceIn(0.25f, 3f))
        // Seed the new item before the history read suspends. Controls and MediaSession can
        // then change playWhenReady while we wait, including a final pause after play.
        val play = if (queueRepeat != null) returning?.playWhenReady ?: true else prefs.getBoolean("autoplay", false)
        player.playWhenReady = play && canPlay
        load = scope.launch {
            val position = initialPlaybackPosition(queueRepeat, rememberProgress, returning) {
                try {
                    historyLock.withLock { if (rememberProgress) app.store.position(item.video) else 0L }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { 0L }
            }
            ensureActive()
            awaitingPosition = false
            selected?.let { start(it, position, player.playWhenReady) }
        }
    }

    private fun quality(): String {
        val network = getSystemService(ConnectivityManager::class.java)
        val mobile = network?.getNetworkCapabilities(network.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        return preferredQuality(prefs.playbackString("quality"),
            prefs.playbackString("networkPlaybackPolicy"), mobile)
    }

    private fun start(stream: Stream, position: Long, play: Boolean) {
        error = false
        selected = stream
        preparing = true
        startingPosition = position.coerceAtLeast(0)
        // Keep signed URLs and request headers out of media IDs and notification text.
        val uri = if (stream.url.startsWith("/")) Uri.fromFile(File(stream.url)) else stream.url.toUri()
        val localized = app.localizedContext()
        val title = localized.getString(R.string.player_notification)
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(localized.getString(R.string.player_open))
            .build()
        val item = MediaItem.Builder().setUri(uri).setMediaMetadata(metadata).build()
        val http = OkHttpDataSource.Factory(app.client).setDefaultRequestProperties(stream.headers)
        val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))
            .setLoadErrorHandlingPolicy(loadPolicy)
        try {
            player.setMediaSource(factory.createMediaSource(item), startingPosition)
            player.playWhenReady = play && canPlay
            player.prepare()
        } catch (_: RuntimeException) {
            error = true
        }
    }

    private fun position() = if (preparing) startingPosition else player.currentPosition

    internal val selectedQuality: Stream? get() = selectedQualityStream(streams, selected)

    internal fun switchTo(stream: Stream) {
        if (!error && (stream == selected || stream == selectedQuality)) return
        // Main serializes quality choices with completion of the initial history read.
        if (awaitingPosition) {
            selected = stream
            return
        }
        load?.cancel()
        recovering = false
        failed.clear()
        retries = 0
        start(stream, position(), player.playWhenReady)
    }

    internal fun recover(manual: Boolean) {
        val current = detail ?: return
        val previous = selected ?: return
        if (recovering) return
        if (manual) {
            retries = 0
            failed.clear()
            // Retry requests playback now; a pause while refreshing must still win.
            player.playWhenReady = canPlay
        }
        val remote = previous.url.startsWith("http://", true) || previous.url.startsWith("https://", true)
        if (!manual && (!remote || retries >= 3)) {
            error = true
            return
        }
        failed += previous.url
        val at = position()
        error = false
        recovering = true
        // Media3 enters IDLE after onPlayerError returns. Do not prepare a fallback inline.
        load = scope.launch(Dispatchers.Main) {
            try {
                if (remote) retries++
                val localItem = current.video.url.toUri().scheme in setOf("file", "content")
                val refreshed: List<Stream> = if (remote && !localItem) {
                    try {
                        val result: Detail = app.api.refreshDetail(current.video)
                        result.streams.filter { it.url.isNotBlank() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                } else emptyList()
                ensureActive()
                if (refreshed.isNotEmpty()) streams = refreshed
                val next = recoveryStream(streams, previous, failed) ?: previous.takeIf { manual }
                if (next == null) error = true else start(next, at, player.playWhenReady)
            } finally {
                if (isActive) recovering = false
            }
        }
    }

    private fun persist() {
        val video = detail?.video ?: return
        val duration = player.duration
        if (preparing || duration <= 0 || !rememberProgress) return
        val at = player.currentPosition.coerceIn(0, duration)
        // Queue items start at zero. A quick skip must not erase an existing standalone resume point.
        if (queueItem && (queueHandle?.quickSkipPending == true ||
                at < RESUME_MIN_MS && player.playbackState != Player.STATE_ENDED)) return
        val store = app.store
        historyScope.launch {
            try {
                historyLock.withLock {
                    // The user may have disabled and cleared history while this save was queued.
                    if (rememberProgress) store.record(video, at, duration)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                // A failed history write must not interrupt playback.
            }
        }
    }

    internal fun visibility(token: Any, shown: Boolean) {
        if (owner !== token) return
        visible = shown
        if (!canPlay) player.pause()
    }

    internal fun detach(token: Any, changingConfiguration: Boolean) {
        if (owner !== token) return
        owner = null
        persist()
        if (changingConfiguration) {
            // A destination or its media (e.g. a deleted download) may not be restored.
            // Any replacement owner cancels this grace period in attach().
            orphanCleanup = scope.launch {
                delay(10_000)
                if (owner == null) stopPlayback()
            }
            return
        }
        stopPlayback()
    }

    private fun stopPlayback() {
        awaitingPosition = false
        load?.cancel()
        detail = null
        selected = null
        queueHandle = null
        player.pause()
        player.stop()
        player.clearMediaItems()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persist()
        player.pause()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        persist()
        scope.cancel()
        player.removeListener(listener)
        session.release()
        player.release()
        super.onDestroy()
    }

    internal companion object {
        const val LOCAL_ACTION = "com.hanestl.flule34.player.BIND_LOCAL"
    }
}
