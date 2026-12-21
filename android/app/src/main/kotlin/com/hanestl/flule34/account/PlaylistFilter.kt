package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Video
import com.hanestl.flule34.translate.TranslationQuery
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

internal enum class PlaylistOrder(val label: Int) {
    SOURCE(R.string.playlist_order), TITLE(R.string.playlist_title),
    VIEWS(R.string.feed_views), LONGEST(R.string.feed_long),
    NEWEST(R.string.shelf_published_desc), OLDEST(R.string.shelf_published_asc),
    RATING(R.string.feed_highest_rated), VOTES(R.string.playlist_most_votes);

    // The history endpoint uses these three server orders. Everywhere else VIEWS
    // and OLDEST use the raw view count and publication date of the loaded videos.
    val historyParameter: String? get() = when (this) {
        SOURCE -> "latest"
        VIEWS -> "popular"
        OLDEST -> "oldest"
        else -> null
    }

    fun sortLabel(history: Boolean): Int = when {
        history && this == VIEWS -> R.string.account_popular
        history && this == OLDEST -> R.string.shelf_watched_asc
        else -> label
    }

    fun sortsLoadedRows(history: Boolean) = this != SOURCE && (!history || historyParameter == null)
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

private val countPattern = Regex("""([0-9]+(?:,[0-9]{3})*(?:[.][0-9]+)?)\s*([kKmMbB万萬億亿]?)""")

// Keep the sort key identical to the integer stored in a library and its archive.
internal fun Video.viewCount(): Long? {
    val value = views.trim()
    value.toLongOrNull()?.let { return it.takeIf { count -> count >= 0 } }
    val match = countPattern.matchEntire(value) ?: return null
    val digits = when (match.groupValues[2].lowercase()) {
        "k" -> 3
        "m" -> 6
        "b" -> 9
        "万", "萬" -> 4
        "亿", "億" -> 8
        else -> 0
    }
    return try {
        match.groupValues[1].replace(",", "").toBigDecimal().movePointRight(digits).longValueExact()
    } catch (_: ArithmeticException) { null }
}

private val relativeAge = Regex("""(\d+)\s*(second|minute|hour|day|week|month|year)s?\s+ago|(\d+)\s*(秒|分钟|分鐘|小时|小時|天|周|週|个月|個月|月|年)\s*前""")

private fun relativeSeconds(value: String): Long? {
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
    return null
}

// A relative label is an estimate at observation time. Never rebase it on import or re-sort.
internal fun storedPublication(label: String, observedAt: Long?): String {
    val age = relativeSeconds(label.trim().lowercase()) ?: return label
    if (observedAt == null || observedAt !in 1L..253402300799L || age > observedAt) return ""
    return java.time.Instant.ofEpochSecond(observedAt - age).toString()
}

internal fun publishedAge(label: String, nowEpochSeconds: Long): Long? {
    val value = label.trim().lowercase()
    if (value.isEmpty()) return null
    relativeSeconds(value)?.let { return it }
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
    val historyPageOrder: PlaylistOrder? get() = order.takeIf { it.historyParameter != null }

    val historySort: String get() = order.historyParameter ?: "latest"

    // History order reflects viewing activity, not publication dates or raw view counts.
    fun historyLocalFilter() = if (historyPageOrder == null) this else copy(order = PlaylistOrder.SOURCE)

    private inline fun forEachMatch(source: List<Video>, translations: TranslationQuery?,
                                    needDuration: Boolean, emit: (Video, Long?) -> Unit) {
        val term = query.trim()
        val durationFilter = custom.active || length != PlaylistLength.ANY
        for (video in source) {
            if ((video.rating ?: 0) < minRating || (video.ratingVotes ?: 0) < minVotes) continue
            if (term.isNotEmpty() && !(translations?.matches(video) ?: video.title.contains(term, ignoreCase = true))) continue
            val seconds = if (durationFilter || needDuration) video.seconds() else null
            if (custom.active) {
                if (!custom.includes(seconds)) continue
            } else if (!length.includes(seconds)) continue
            emit(video, seconds)
        }
    }

    fun hasEnoughMatches(source: List<Video>, minimum: Int = 8, translations: TranslationQuery? = null): Boolean {
        if (minimum <= 0) return true
        if (!active || source.size < minimum) return source.size >= minimum
        var count = 0
        forEachMatch(source, translations, needDuration = false) { _, _ -> if (++count == minimum) return true }
        return false
    }

    private inline fun <K : Comparable<K>> sortedMatches(
        source: List<Video>, translations: TranslationQuery?, descending: Boolean = false, key: (Video, Long?) -> K,
    ): List<Video> {
        val keyed = ArrayList<Pair<Video, K>>()
        forEachMatch(source, translations, order == PlaylistOrder.LONGEST) { video, seconds ->
            keyed.add(video to key(video, seconds))
        }
        if (descending) keyed.sortByDescending { it.second } else keyed.sortBy { it.second }
        return keyed.map { it.first }
    }

    fun select(source: List<Video>, translations: TranslationQuery? = null): List<Video> {
        if (!active) return source
        return when (order) {
            PlaylistOrder.TITLE -> sortedMatches(source, translations) { video, _ -> video.title.lowercase() }
            PlaylistOrder.VIEWS -> sortedMatches(source, translations, descending = true) { video, _ -> video.viewCount() ?: -1L }
            PlaylistOrder.LONGEST -> sortedMatches(source, translations, descending = true) { _, seconds -> seconds ?: -1L }
            PlaylistOrder.NEWEST, PlaylistOrder.OLDEST -> {
                val now = System.currentTimeMillis() / 1000
                sortedMatches(source, translations) { video, _ ->
                    val age = publishedAge(video.publishedLabel, now)
                    if (age == null) Long.MAX_VALUE else if (order == PlaylistOrder.OLDEST) -age else age
                }
            }
            PlaylistOrder.SOURCE, PlaylistOrder.RATING, PlaylistOrder.VOTES -> {
                val matches = ArrayList<Video>()
                forEachMatch(source, translations, needDuration = false) { video, _ -> matches.add(video) }
                if (order == PlaylistOrder.RATING) matches.sortByDescending { it.rating ?: -1 }
                if (order == PlaylistOrder.VOTES) matches.sortByDescending { it.ratingVotes ?: -1 }
                matches
            }
        }
    }

    fun queueComplete(end: Boolean) = active || end
    fun shouldLoadMore(loaded: Int, end: Boolean) = active && !end && loaded < 5
}
