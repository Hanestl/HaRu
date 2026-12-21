package com.hanestl.flule34.player

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hanestl.flule34.Detail
import com.hanestl.flule34.Stream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal fun SharedPreferences.playbackString(key: String): String? = try {
    getString(key, null)
} catch (_: ClassCastException) {
    null
}

internal fun useLandscapeFullscreen(value: String?): Boolean = value != "device"

internal data class QueueReturn(val positionMs: Long, val playWhenReady: Boolean)

// A metadata refresh may replace the Detail instance without changing any signed source.
internal fun Detail.samePlaybackAs(other: Detail) = video.site == other.video.site &&
    video.id == other.video.id && video.url == other.video.url && streams == other.streams

// Both repeat settings belong to queue playback. Only standalone videos resume from history.
internal inline fun initialPlaybackPosition(
    queueRepeat: Boolean?, rememberProgress: Boolean, returning: QueueReturn? = null, read: () -> Long,
): Long = when {
    queueRepeat != null -> returning?.positionMs ?: 0L
    rememberProgress -> read()
    else -> 0L
}

internal fun preferredQuality(quality: String?, policy: String?, mobile: Boolean): String {
    val selected = when (quality) {
        "auto", "2160p", "1080p", "720p", "480p", "360p" -> quality
        else -> "1080p"
    }
    return when (policy) {
        "dataSaver" -> if (mobile) "360p" else "720p"
        "alwaysDefault" -> selected
        else -> if (mobile && (height(selected) ?: Int.MAX_VALUE) > 480) "480p" else selected
    }
}

private val progressive = Regex("""([0-9]{3,4})\s*p\b""", RegexOption.IGNORE_CASE)
private val dimensions = Regex("""[0-9]{3,5}\s*[x×]\s*([0-9]{3,5})""", RegexOption.IGNORE_CASE)
private val bare = Regex("[0-9]{3,4}")
private val fileHeight = Regex("""_([0-9]{3,4})p?[.]mp4(?:[?#]|$)""", RegexOption.IGNORE_CASE)

private fun height(label: String, url: String = ""): Int? {
    if (label.contains("8k", ignoreCase = true)) return 4320
    if (label.contains("4k", ignoreCase = true)) return 2160
    fun Regex.numberIn(value: String) = find(value)?.groupValues?.get(1)?.toIntOrNull()
    return progressive.numberIn(label) ?: dimensions.numberIn(label)
        ?: bare.matchEntire(label.trim())?.value?.toIntOrNull() ?: fileHeight.numberIn(url)
}

private fun Stream.height() = height(quality, url)

// The player keeps its prepared URL. A refreshed menu may have new signatures and headers.
internal fun selectedQualityStream(streams: List<Stream>, playing: Stream?): Stream? {
    if (playing == null) return null
    streams.firstOrNull { it == playing }?.let { return it }
    streams.firstOrNull { it.url == playing.url }?.let { return it }
    val label = playing.quality.trim()
    if (label.isEmpty()) return null
    return streams.firstOrNull { it.quality.trim().equals(label, ignoreCase = true) }
}

internal fun chooseStream(streams: List<Stream>, quality: String): Stream? {
    if (quality != "auto") streams.firstOrNull { it.quality.equals(quality, ignoreCase = true) }?.let { return it }
    val target = height(quality) ?: Int.MAX_VALUE
    val ranked = streams.mapNotNull { stream -> stream.height()?.let { it to stream } }
    return (ranked.filter { it.first <= target }.maxByOrNull { it.first }
        ?: ranked.minByOrNull { it.first })?.second ?: streams.lastOrNull()
}

internal fun recoveryStream(streams: List<Stream>, failed: Stream, excluded: Set<String>): Stream? {
    val candidates = streams.filter { it.url.isNotBlank() && it.url !in excluded }
    candidates.firstOrNull { it.quality == failed.quality }?.let { return it }
    val target = failed.height() ?: return candidates.firstOrNull()
    return candidates.filter { (it.height() ?: Int.MAX_VALUE) < target }
        .maxByOrNull { it.height() ?: 0 } ?: candidates.firstOrNull()
}

// Media3 reports only the current buffered end. Keep observed spans without filling seek gaps.
internal fun mergeBufferedRanges(previous: List<LongRange>, position: Long, bufferedEnd: Long): List<LongRange> {
    val start = position.coerceAtLeast(0)
    if (bufferedEnd <= start || previous.any { start >= it.first && bufferedEnd <= it.last }) return previous
    val first = previous.indexOfFirst { it.last >= start }
    if (first < 0) return previous + listOf(start..bufferedEnd)
    var end = bufferedEnd
    var next = first
    while (next < previous.size && previous[next].first <= end) {
        end = maxOf(end, previous[next].last)
        next++
    }
    return buildList {
        addAll(previous.subList(0, first))
        add(minOf(start, previous[first].first)..end)
        addAll(previous.subList(next, previous.size))
    }
}

internal class TemporarySpeedBoost(
    private val speed: () -> Float,
    private val setSpeed: (Float) -> Unit,
) {
    private var previous by mutableStateOf<Float?>(null)
    val active: Boolean get() = previous != null

    fun start(): Boolean {
        if (active) return false
        return try {
            previous = speed()
            setSpeed(2f)
            true
        } catch (_: RuntimeException) {
            stop()
            false
        }
    }

    fun stop() {
        val restore = previous ?: return
        previous = null
        try {
            // A replacement stream or an explicit speed change can already have taken over.
            if (restore != 2f && speed() == 2f) setSpeed(restore)
        } catch (_: RuntimeException) {
            // The player can be released before the gesture is cancelled.
        }
    }
}

internal enum class Axis { Seek, Volume }

internal class PlayerDrag(private val downX: Float, private val downY: Float, private val threshold: Float) {
    var axis: Axis? = null
        private set
    var dx = 0f
        private set
    var dy = 0f
        private set

    fun update(x: Float, y: Float) {
        dx = x - downX
        dy = y - downY
        if (axis == null) axis = dragAxis(dx, dy, threshold)
    }
}

internal fun dragAxis(dx: Float, dy: Float, threshold: Float): Axis? = when {
    dx * dx + dy * dy < threshold * threshold -> null
    abs(dx) >= abs(dy) -> Axis.Seek
    else -> Axis.Volume
}

internal fun dragPosition(start: Long, duration: Long, dx: Float, width: Int): Long {
    if (width <= 0 || duration <= 0) return start
    val span = minOf(duration, 600_000L)
    return (start + (dx.toDouble() / width * span).roundToLong()).coerceIn(0, duration)
}

internal fun dragVolume(start: Float, dy: Float, height: Int): Float =
    (if (height <= 0) start else start - dy / height).coerceIn(0f, 1f)

// Keep the HUD and the system setting on the same discrete volume step.
internal class VolumeDrag(private val initial: Int, private val max: Int) {
    private var last = initial
    fun adjust(dy: Float, height: Int, set: (Int) -> Unit): Int {
        val level = dragVolume(initial.toFloat() / max, dy, height)
        val step = (level * max).roundToInt()
        if (step != last) {
            last = step
            set(step)
        }
        return (100f * step / max).roundToInt()
    }
}

internal fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    val minutes = seconds / 60
    return if (minutes >= 60) {
        String.format(Locale.ROOT, "%d:%02d:%02d", minutes / 60, minutes % 60, seconds % 60)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, seconds % 60)
    }
}
