package com.hanestl.flule34.player

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.storage.LocalStore
import com.hanestl.flule34.storage.PlaybackHistory
import com.hanestl.flule34.storage.storageId
import com.hanestl.flule34.Video
import com.hanestl.flule34.storage.RESUME_MIN_MS
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.core.net.toUri
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.localizedContext
import com.hanestl.flule34.R
import com.hanestl.flule34.Stream
import java.io.File
import kotlinx.coroutines.*

// Final writes survive service recreation. LocalStore serializes them with history reads and edits.
private val historyScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

internal suspend fun disablePlaybackHistory(prefs: SharedPreferences, store: LocalStore) =
    withContext(NonCancellable) { store.disableHistory(prefs) }

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@PlaybackService
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loadPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            // Reopening an incompatible range through the same loader would splice versions.
            if (loadErrorInfo.exception is ResumeRejected) return C.TIME_UNSET
            val response = loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException
            // A gone URL needs a fresh source, not another request to the same address.
            if (response != null && (response.responseCode == 410 ||
                    response.playbackIssue() != LoadIssue.GENERIC)) return C.TIME_UNSET
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }
    private val app get() = application as HaruApp
    private val prefs get() = app.prefs
    private val rememberProgress get() = prefs.getBoolean("rememberPlaybackProgress", true) && !prefs.getBoolean(PRIVATE_MODE, false)
    private var session: MediaSession? = null
    internal lateinit var player: ExoPlayer
        private set
    private var owner: Any? = null
    private var detail: Detail? = null
    private var history: PlaybackHistory? = null
    private var sourceOwner: String? = null
    private var queueItem = false
    private var queueHandle: PlaybackPauseHandle? = null
        set(value) {
            if (field === value) return
            if (field?.boundQueueService === this) field?.boundQueueService = null
            nextHead = null
            field = value
            value?.boundQueueService = this
        }
    private var nextHead: NextHead? = null
    private var headGeneration = -1L
    private val publicPreload by lazy { PublicPreload() }
    private var load: Job? = null
    private var awaitingPosition = false
    private var orphanCleanup: Job? = null
    private val failed = mutableSetOf<String>()
    private var retries = 0
    private var startingPosition = 0L
    private var preparing = false
    private var visible = true
    private val canPlay get() = replay?.parked != true && (visible || prefs.getBoolean("background", true))
    internal var streams by mutableStateOf<List<Stream>>(emptyList())
        private set
    internal var selected by mutableStateOf<Stream?>(null)
        private set
    internal var recovering by mutableStateOf(false)
        private set
    internal var issue by mutableStateOf<LoadIssue?>(null)
        private set
    internal val error get() = issue != null
    internal var sourceRevision by mutableLongStateOf(0L)
        private set

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (endHold != null && player.playbackState != Player.STATE_READY) discardHeld()
            // A decoder consuming buffered bytes can be network-quiet between segment requests.
            val online = selected?.url?.let { it.startsWith("https://") || it.startsWith("http://") } == true
            app.foregroundLoads.streaming(online && replay?.parked != true && (player.isLoading || player.isPlaying ||
                player.playbackState == Player.STATE_BUFFERING))
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            queueHandle?.onPlayWhenReadyChanged(playWhenReady)
            if (!playWhenReady) persist()
            else if (!canPlay) player.pause()
            else if (!queueItem && replay != null) {
                player.repeatMode = if (prefs.getBoolean("loop", true)) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && rememberProgress) history?.played()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // A paused user seek is intentional. A restored position or a source replacement is not.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && rememberProgress) history?.played()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) preparing = false
            if (playbackState == Player.STATE_ENDED) persist()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (endHold != null) return discardHeld()
            recover(manual = false, failure = error)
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
        openSession()
        scope.launch {
            while (isActive) {
                delay(5_000)
                if (player.isPlaying) persist()
            }
        }
    }

    private fun openSession() {
        val builder = MediaSession.Builder(this, player)
        packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            builder.setSessionActivity(PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        session = builder.build().also { addSession(it) }
    }

    override fun onBind(intent: Intent?): IBinder? {
        val standard = super.onBind(intent)
        return if (intent?.action == LOCAL_ACTION) LocalBinder() else standard
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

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
        if (owner !== token) return
        val paused = queueHandle?.pausedDuringSwitch == true
        attach(token, item, visible, repeat, returning = if (paused) QueueReturn(0L, false) else null,
            queueHandle = queueHandle)
    }

    internal fun attach(token: Any, item: Detail, isVisible: Boolean, queueRepeat: Boolean? = null,
                        returning: QueueReturn? = null, queueHandle: PlaybackPauseHandle? = null) {
        if (endHold != null) {
            val reuse = isVisible && queueRepeat == null && detail === item && mayReturn() &&
                selected in item.streams && quality() == sourcePolicy
            finishHold()
            if (reuse) {
                owner = token
                visible = true
                this.queueHandle = queueHandle
                replay?.resume()
                app.foregroundLoads.streaming(player.isLoading)
                player.repeatMode = Player.REPEAT_MODE_OFF
                player.setPlaybackSpeed(prefs.getFloat("speed", 1f).coerceIn(0.25f, 3f))
                openSession()
                history?.reset()
                player.playWhenReady = prefs.getBoolean("autoplay", false)
                return
            }
            stopPlayback()
        }
        if (session == null) openSession()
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
        replay?.discard()
        replay = null
        detail = null
        player.stop()
        player.clearMediaItems()
        detail = item
        history = app.store.playbackHistory(item.video)
        sourceOwner = account(item.video)
        queueItem = queueRepeat != null
        this.queueHandle = queueHandle
        streams = item.streams.filter { it.url.isNotBlank() }
        failed.clear()
        retries = 0
        issue = if (streams.isEmpty()) LoadIssue.GENERIC else null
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
        val visit = history
        load = scope.launch {
            val position = initialPlaybackPosition(queueRepeat, rememberProgress, returning) {
                try {
                    app.store.position(item.video)
                } catch (e: CancellationException) { throw e } catch (_: Exception) {
                    if (history === visit) history = null
                    0L
                }
            }
            ensureActive()
            awaitingPosition = false
            val resume = if (queueRepeat == null && (!rememberProgress || visit?.valid != true)) 0L else position
            selected?.let { start(it, resume, player.playWhenReady) }
        }
    }

    private fun quality(): String {
        val network = getSystemService(ConnectivityManager::class.java)
        val mobile = network?.getNetworkCapabilities(network.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        return preferredQuality(prefs.playbackString("quality"),
            prefs.playbackString("networkPlaybackPolicy"), mobile)
    }

    private fun headEnabled() = prefs.getBoolean("prefetch", true) && !prefs.getBoolean(PRIVATE_MODE, false)

    private fun account(video: Video) = prefs.getString("account_${video.site.name}_id", null)

    internal fun dropHead(handle: PlaybackPauseHandle) {
        if (queueHandle === handle) nextHead = null
    }

    internal suspend fun warmNext(handle: PlaybackPauseHandle, currentKey: String, target: Video) {
        val id = account(target)
        val generation = app.playbackCache.generation(target.site)
        fun ready() = queueHandle === handle && owner != null && visible && headEnabled() &&
            detail?.video?.storageId == currentKey && account(target) == id && !recovering && !preparing &&
            app.playbackCache.generation(target.site) == generation &&
            canWarmHead(player.isPlaying, player.currentPosition, player.duration, player.bufferedPosition)
        val warmed = whileBuffered(::ready) {
            val metered = getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false
            publicPreload.warm(target, quality(), metered, id)
        }
        if (ready()) {
            nextHead = warmed
            headGeneration = generation
        }
    }

    private fun start(stream: Stream, position: Long, play: Boolean) {
        val original = detail ?: return
        val video = original.video
        if (sourceOwner != account(video)) {
            issue = LoadIssue.GENERIC
            return
        }
        issue = null
        sourceRevision++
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
        val candidate = nextHead
        nextHead = null
        val head = if (candidate != null && queueItem && headEnabled() && startingPosition == 0L) {
            if (headGeneration == app.playbackCache.generation(video.site)) candidate.match(video, account(video), stream)
            else null
        } else null
        sourcePolicy = quality()
        val access = if (!queueItem && !prefs.getBoolean(PRIVATE_MODE, false) &&
            (stream.url.startsWith("https://") || stream.url.startsWith("http://127.0.0.1:"))) {
            ReplayAccess(stream.url, SystemClock::elapsedRealtime)
        } else null
        replay?.discard()
        replay = access
        // A paused network item needs only its current period. Enable looping when play starts.
        if (access != null && !play) player.repeatMode = Player.REPEAT_MODE_OFF
        val generation = app.playbackCache.generation(video.site)
        val id = account(video)
        stillCurrent = {
            detail?.samePlaybackAs(original) == true && account(video) == id && !prefs.getBoolean(PRIVATE_MODE, false) &&
                app.playbackCache.generation(video.site) == generation
        }
        val upstream = access?.monitor(app.client, stream.headers)
            ?: OkHttpDataSource.Factory(app.client).setDefaultRequestProperties(stream.headers)
        val source = app.playbackCache.factory(video, stream, upstream, head)
        val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, source))
            .setLoadErrorHandlingPolicy(loadPolicy)
        try {
            player.setMediaSource(factory.createMediaSource(item), startingPosition)
            player.playWhenReady = play && canPlay
            player.prepare()
        } catch (_: RuntimeException) {
            issue = LoadIssue.GENERIC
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
        // Once the new source starts preparing, detach cannot read a reliable duration.
        persist()
        start(stream, position(), player.playWhenReady)
    }

    internal fun recover(manual: Boolean, failure: PlaybackException? = null) {
        val current = detail ?: return
        val previous = selected ?: return
        if (recovering) return
        val remote = previous.url.startsWith("http://", true) || previous.url.startsWith("https://", true)
        val problem = failure?.playbackIssue() ?: LoadIssue.GENERIC
        if (sourceOwner != account(current.video) || !manual &&
            (!remote || retries >= 3 || problem != LoadIssue.GENERIC)) {
            issue = problem
            return
        }
        if (manual) {
            retries = 0
            failed.clear()
            // Retry requests playback now; a pause while refreshing must still win.
            player.playWhenReady = canPlay
        }
        failed += previous.url
        val at = position()
        issue = null
        recovering = true
        // Media3 enters IDLE after onPlayerError returns. Do not prepare a fallback inline.
        load = scope.launch(Dispatchers.Main) {
            try {
                if (remote) retries++
                // Discard a rejected prefix or interrupted replay. Start a fresh media period,
                // never let the same extractor splice bytes or reuse the failed prefix.
                if (retries == 1 && failure?.cause is ResumeRejected) {
                    nextHead = null
                    start(previous, at, player.playWhenReady)
                    return@launch
                }
                val localItem = current.video.url.toUri().scheme in setOf("file", "content")
                if (remote && !localItem) {
                    val generation = app.playbackCache.generation(current.video.site)
                    val refreshed = try {
                        app.api.refreshDetail(current.video).streams.filter { it.url.isNotBlank() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ensureActive()
                        issue = e.playbackIssue()
                        return@launch
                    }
                    ensureActive()
                    if (sourceOwner != account(current.video) || generation != app.playbackCache.generation(current.video.site)) {
                        issue = LoadIssue.GENERIC
                        return@launch
                    }
                    if (refreshed.isNotEmpty()) streams = refreshed
                }
                val next = recoveryStream(streams, previous, failed) ?: previous.takeIf { manual }
                if (next == null) issue = LoadIssue.GENERIC else start(next, at, player.playWhenReady)
            } finally {
                if (isActive) recovering = false
            }
        }
    }

    private fun persist() {
        val video = detail?.video ?: return
        val visit = history?.takeIf { it.canSave } ?: return
        val duration = player.duration
        if (preparing || duration <= 0 || !rememberProgress) return
        val at = player.currentPosition.coerceIn(0, duration)
        // Queue items start at zero. A quick skip must not erase an existing standalone resume point.
        if (queueItem && (queueHandle?.quickSkipPending == true ||
                at < RESUME_MIN_MS && player.playbackState != Player.STATE_ENDED)) return
        val store = app.store
        historyScope.launch {
            try {
                // Check again under the store lock: history may have been disabled while queued.
                store.record(video, at, duration) { visit.valid && rememberProgress }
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

    private var replay: ReplayAccess? = null
    private var sourcePolicy: String? = null
    private var stillCurrent: (() -> Boolean)? = null
    private var endHold: (() -> Unit)? = null

    private fun mayReturn(): Boolean = !queueItem && !recovering && !error && !preparing &&
        player.playbackState == Player.STATE_READY && player.bufferedPosition > player.currentPosition &&
        player.duration - player.currentPosition > minOf(15_000L, player.duration / 4) &&
        (rememberProgress || player.currentPosition == 0L) && replay?.authorized() == true &&
        history?.valid == true && stillCurrent?.invoke() == true

    // Keep just the existing binding, never start a service for this. Dropping the session
    // disconnects controllers and removes notification controls while the screen is absent.
    internal fun holdForReturn(token: Any, lifecycle: Lifecycle, valid: (Detail) -> Boolean, unbind: () -> Unit): Boolean {
        val item = detail ?: return false
        // A popped destination may already have stopped. The Activity must still be resumed.
        if (owner !== token || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !mayReturn() || !valid(item)) return false
        persist()
        owner = null
        queueHandle = null
        visible = false
        replay?.park()
        app.foregroundLoads.streaming(false)
        player.pause()
        player.repeatMode = Player.REPEAT_MODE_OFF
        session?.let { removeSession(it); it.release() }
        session = null
        stopSelf()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) discardHeld()
        }
        val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == PRIVATE_MODE || key == "account_${item.video.site.name}_id" ||
                key == "rememberPlaybackProgress" || key == "videoCacheMiB") discardHeld()
        }
        val deadline = SystemClock.elapsedRealtime() + 6_000L
        val current = stillCurrent
        stillCurrent = { current?.invoke() == true && SystemClock.elapsedRealtime() < deadline && valid(item) }
        endHold = {
            lifecycle.removeObserver(observer)
            prefs.unregisterOnSharedPreferenceChangeListener(changes)
            orphanCleanup?.cancel()
            orphanCleanup = null
            stillCurrent = current
            unbind()
        }
        lifecycle.addObserver(observer)
        prefs.registerOnSharedPreferenceChangeListener(changes)
        orphanCleanup = scope.launch {
            do { delay(250) } while (mayReturn())
            discardHeld()
        }
        return true
    }

    private fun finishHold() {
        val release = endHold ?: return
        endHold = null
        release()
    }

    private fun discardHeld() {
        if (endHold == null) return
        finishHold()
        stopPlayback()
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
        replay?.discard()
        replay = null
        stillCurrent = null
        awaitingPosition = false
        load?.cancel()
        detail = null
        history = null
        sourceOwner = null
        selected = null
        queueHandle = null
        player.pause()
        player.stop()
        player.clearMediaItems()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        discardHeld()
        persist()
        player.pause()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        replay?.discard()
        finishHold()
        persist()
        queueHandle = null
        scope.cancel()
        player.removeListener(listener)
        app.foregroundLoads.streaming(false)
        session?.release()
        player.release()
        super.onDestroy()
    }

    internal companion object {
        const val LOCAL_ACTION = "com.hanestl.flule34.player.BIND_LOCAL"
    }
}
