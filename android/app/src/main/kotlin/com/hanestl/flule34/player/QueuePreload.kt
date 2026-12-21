package com.hanestl.flule34.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.hanestl.flule34.Detail
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.SettingsSlice
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import com.hanestl.flule34.app
import com.hanestl.flule34.account.QueueMode
import com.hanestl.flule34.rememberPreferenceValues
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

private val preloadOptions = SettingsSlice(
    text = Site.entries.mapTo(mutableSetOf()) { "account_${it.name}_id" } + setOf("quality", "networkPlaybackPolicy"),
    flags = setOf("prefetch", PRIVATE_MODE),
)

// One queue, one candidate, one consumption. Never use a prefix with a different stream,
// identity, account, or an identically numbered video from the other site.
internal class NextHead(
    private val videoKey: String, private val owner: String?, private val stream: Stream,
    private val data: MediaHead, private val saved: Long = System.nanoTime(),
) {
    fun match(video: Video, account: String?, selected: Stream, now: Long = System.nanoTime()): MediaHead? =
        data.takeIf { videoKey == video.storageId && account == owner && selected == stream &&
            now - saved in 0..120_000_000_000L }
}

internal fun canWarmHead(playing: Boolean, position: Long, duration: Long, buffered: Long): Boolean {
    if (!playing || position < 0 || duration <= position) return false
    return duration - position <= 90_000 && (buffered >= duration - 200 || buffered - position >= 12_000)
}

// The observer runs on the player thread. Immediately relinquish bandwidth when playback
// starts to stall, changes owner, or no longer points at this candidate.
internal suspend fun <T> whileBuffered(ready: () -> Boolean, block: suspend () -> T?): T? = coroutineScope {
    while (!ready()) delay(350)
    val work = async { block() }
    while (!work.isCompleted) {
        delay(250)
        if (!ready()) {
            work.cancel()
            return@coroutineScope null
        }
    }
    work.await()
}

@Composable
internal fun PreloadNext(
    pause: PlaybackPauseHandle, current: Detail?, target: Video?, switching: Boolean, mode: QueueMode,
) {
    val service = pause.boundQueueService
    val settings = rememberPreferenceValues(app().prefs, preloadOptions)
    DisposableEffect(service, pause) {
        onDispose { service?.dropHead(pause) }
    }
    LaunchedEffect(service, pause, current?.video?.storageId, target?.storageId, settings, switching, mode) {
        if (service == null) return@LaunchedEffect
        // Keep a completed head while the queue loads its next detail. The service consumes
        // it synchronously on selection (including automatic background advances).
        val enabled = settings["prefetch"] != false && settings[PRIVATE_MODE] != true
        if (switching && enabled) return@LaunchedEffect
        service.dropHead(pause)
        if (!enabled || current == null || target == null || target.storageId == current.video.storageId) return@LaunchedEffect
        try {
            service.warmNext(pause, current.video.storageId, target)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* Only a real play attempt may prompt for verification or failure. */ }
    }
}
