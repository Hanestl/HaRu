package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Video
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

internal enum class PlaylistOrder(val label: Int) {
    SOURCE(R.string.playlist_order), TITLE(R.string.playlist_title),
    VIEWS(R.string.feed_views), LONGEST(R.string.feed_long),
    NEWEST(R.string.account_latest), OLDEST(R.string.account_oldest),
    RATING(R.string.feed_rated), VOTES(R.string.playlist_most_votes),
}

internal enum class PlaylistLength(val label: Int, val range: LongRange? = null) {
    ANY(R.string.feed_all), SHORT(R.string.playlist_short, 0L..300L),
    MEDIUM(R.string.playlist_medium, 300L..1200L), LONG(R.string.playlist_long, 1200L..3600L),
    EXTRA_LONG(R.string.playlist_extra_long, 3600L..36000L);

    fun includes(seconds: Long?) = range == null || (seconds != null && seconds in range)
}

internal data class DurationBounds(val min: Int?, val max: Int?) {
    val active get() = min != null || max != null
    fun includes(seconds: Long?) = seconds != null && seconds >= (min ?: 0) && (max == null || seconds <= max)

    companion object {
        fun parse(from: String, to: String): DurationBounds? {
            val low = if (from.isBlank()) null else from.trim().toIntOrNull()?.takeIf { it in 0..36000 } ?: return null
            val high = if (to.isBlank()) null else to.trim().toIntOrNull()?.takeIf { it in 0..36000 } ?: return null
            if (low != null && high != null && low > high) return null
            return DurationBounds(low, high)
        }
    }
}

private fun Video.seconds(): Long? {
    val parts = duration.trim().split(':')
    if (parts.size !in 2..3) return null
    var total = 0L
    for ((i, part) in parts.withIndex()) {
        val value = part.toIntOrNull() ?: return null
        if (value < 0 || i > 0 && value >= 60) return null
        total = total * 60 + value
    }
    return total
}

private val countPattern = Regex("""([0-9]+(?:[.][0-9]+)?)\s*([kKmMbB万萬億亿]?)""")
private fun Video.viewCount(): Double {
    val match = countPattern.find(views.replace(",", "")) ?: return -1.0
    val multiplier = when (match.groupValues[2].lowercase()) {
        "k" -> 1e3
        "m" -> 1e6
        "b" -> 1e9
        "万", "萬" -> 1e4
        "亿", "億" -> 1e8
        else -> 1.0
    }
    return match.groupValues[1].toDouble() * multiplier
}

private val relativeAge = Regex("""(\d+)\s*(second|minute|hour|day|week|month|year)s?\s+ago|(\d+)\s*(秒|分钟|分鐘|小时|小時|天|周|週|个月|個月|月|年)\s*前""")

internal fun publishedAge(label: String, nowEpochSeconds: Long): Long? {
    val value = label.trim().lowercase()
    when (value) {
        "" -> return null
        "just now", "today", "今天" -> return 0L
        "yesterday", "昨天" -> return 86400L
    }
    val match = relativeAge.find(value)?.groupValues
    if (match != null) {
        val n = (match[1] + match[3]).toIntOrNull() ?: return null
        val unit = when (match[2] + match[4]) {
            "second", "秒" -> 1L
            "minute", "分钟", "分鐘" -> 60L
            "hour", "小时", "小時" -> 3600L
            "day", "天" -> 86400L
            "week", "周", "週" -> 604800L
            "month", "个月", "個月", "月" -> 2592000L
            else -> 31536000L
        }
        return n * unit
    }
    return try {
        val timestamp = value.uppercase().replace(' ', 'T')
        val epochSeconds = when {
            timestamp.length == 10 -> LocalDate.parse(timestamp).atStartOfDay(ZoneId.systemDefault()).toEpochSecond()
            timestamp.endsWith('Z') || timestamp.drop(10).any { it == '+' || it == '-' } ->
                OffsetDateTime.parse(timestamp).toEpochSecond()
            else -> LocalDateTime.parse(timestamp).atZone(ZoneId.systemDefault()).toEpochSecond()
        }
        (nowEpochSeconds - epochSeconds).coerceAtLeast(0L)
    } catch (_: DateTimeParseException) { null }
}

internal data class PlaylistFilter(
    val query: String = "",
    val order: PlaylistOrder = PlaylistOrder.SOURCE,
    val length: PlaylistLength = PlaylistLength.ANY,
    val minRating: Int = 0,
    val minVotes: Int = 0,
    val custom: DurationBounds = DurationBounds(null, null),
) {
    val activeCount: Int get() =
        (if (order != PlaylistOrder.SOURCE) 1 else 0) +
        (if (length != PlaylistLength.ANY || custom.active) 1 else 0) +
        (if (minRating > 0) 1 else 0) + (if (minVotes > 0) 1 else 0)
    val active get() = query.isNotBlank() || activeCount != 0
    fun resetFilters() = PlaylistFilter(query = query)

    // Local sorts share the same pages. Entering or leaving site order starts at page one,
    // even though both modes request "latest".
    val historyPageOrder: PlaylistOrder? get() = when (order) {
        PlaylistOrder.SOURCE, PlaylistOrder.VIEWS, PlaylistOrder.OLDEST -> order
        else -> null
    }

    val historySort: String get() = when (historyPageOrder) {
        PlaylistOrder.VIEWS -> "popular"
        PlaylistOrder.OLDEST -> "oldest"
        else -> "latest"
    }

    // History order reflects viewing activity, not publication dates or raw view counts.
    fun historyLocalFilter() = if (historyPageOrder == null) this else copy(order = PlaylistOrder.SOURCE)

    fun select(source: List<Video>): List<Video> {
        if (!active) return source
        val term = query.trim()
        val matches = source.filter { it.title.contains(term, ignoreCase = true) &&
            (it.rating ?: 0) >= minRating && (it.ratingVotes ?: 0) >= minVotes &&
            when {
                custom.active -> custom.includes(it.seconds())
                length == PlaylistLength.ANY -> true
                else -> length.includes(it.seconds())
            }
        }
        return when (order) {
            PlaylistOrder.SOURCE -> matches
            PlaylistOrder.RATING -> matches.sortedByDescending { it.rating ?: -1 }
            PlaylistOrder.VOTES -> matches.sortedByDescending { it.ratingVotes ?: -1 }
            PlaylistOrder.NEWEST, PlaylistOrder.OLDEST -> {
                val now = System.currentTimeMillis() / 1000
                matches.map { it to publishedAge(it.publishedLabel, now) }.sortedBy { (_, age) ->
                    if (age == null) Long.MAX_VALUE else if (order == PlaylistOrder.OLDEST) -age else age
                }.map { it.first }
            }
            PlaylistOrder.TITLE -> matches.sortedBy { it.title.lowercase() }
            PlaylistOrder.VIEWS -> matches.sortedByDescending { it.viewCount() }
            PlaylistOrder.LONGEST -> matches.sortedByDescending { it.seconds() ?: -1L }
        }
    }

    fun queueComplete(end: Boolean) = active || end
    fun shouldLoadMore(loaded: Int, end: Boolean) = active && !end && loaded < 5
}
