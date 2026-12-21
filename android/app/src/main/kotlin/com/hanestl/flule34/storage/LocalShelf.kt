package com.hanestl.flule34.storage

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.translate.TranslationQuery
import com.hanestl.flule34.account.storedPublication

enum class LocalShelf { LATER, BROWSE }
enum class WatchFilter { ALL, IN_PROGRESS, COMPLETED, BROWSED, UNFINISHED }
data class LocalEntry(
    val video: Video, val updatedAt: Long, val positionMs: Long = 0, val durationMs: Long = 0,
    val completed: Boolean = false, val played: Boolean = false,
)

// The single implicit profile cannot collide with website accounts or user-named libraries.
private const val PROFILE = "local"
private const val TABLE = "local_shelf_videos"
private const val SCOPE = "profile=? AND shelf=?"
private const val KEY = "$SCOPE AND video_id=?"

internal fun SQLiteDatabase.hasLocalVideo(shelf: LocalShelf, video: Video) =
    rawQuery("SELECT 1 FROM $TABLE WHERE $KEY", arrayOf(PROFILE, shelf.name, video.storageId)).use {
        it.moveToFirst()
    }

internal fun SQLiteDatabase.addLocalVideo(shelf: LocalShelf, video: Video, revisit: Boolean = false): Boolean {
    val fields = ContentValues()
    rawQuery("SELECT * FROM $TABLE WHERE $KEY", arrayOf(PROFILE, shelf.name, video.storageId)).use { cursor ->
        if (cursor.moveToFirst()) {
            if (!revisit) return false
            // A visit from a download or restored route can have much sparser metadata.
            DatabaseUtils.cursorRowToContentValues(cursor, fields)
        }
    }
    val now = nowSeconds()
    fields.apply {
        put("profile", PROFILE)
        put("shelf", shelf.name)
        put("video_id", video.storageId)
        put("added_at", now)
        if (!containsKey("title") || video.title.isNotBlank() && video.title != video.id) {
            put("title", video.title.ifBlank { video.id })
        }
        val slug = video.slug
        if (!containsKey("slug") || slug != "video" && slug != video.id) put("slug", slug)
        if (!containsKey("author") || video.author.isNotBlank()) put("author", video.author)
        // SQLite lower() only folds ASCII. Normalize the searchable fields in Kotlin instead.
        put("search_text", listOf(getAsString("title"), getAsString("author"), video.id).joinToString("\n").lowercase())
        if (video.thumbnail.isNotBlank()) put("thumbnail_url", video.thumbnail)
        if (video.preview.isNotBlank()) put("preview_url", video.preview)
        if (video.duration.isNotBlank()) put("duration_label", video.duration)
        if (video.publishedLabel.isNotBlank()) put("published_label", storedPublication(video.publishedLabel, now))
        if (video.views.isNotBlank()) put("views", video.views)
        video.rating?.let { put("rating", it) }
        video.ratingVotes?.let { put("rating_votes", it) }
    }
    // REPLACE assigns a new rowid so even same-second revisits move to the front.
    replaceOrThrow(TABLE, null, fields)
    return true
}

internal fun SQLiteDatabase.readLocalVideos(
    shelf: LocalShelf, query: String, site: Site?, limit: Int, offset: Int, filter: WatchFilter,
    translations: TranslationQuery? = null,
): List<LocalEntry> {
    require(limit > 0 && offset >= 0)
    val history = shelf == LocalShelf.BROWSE
    val args = mutableListOf(PROFILE, shelf.name)
    // Only merge keys. The left join on the displayed page recovers rich visit metadata;
    // playing from a queue, or disabling visit logging, can produce progress without a visit.
    val recent = if (history) "coalesce(p.updated_at > s.added_at, 0)" else "0"
    val extra = if (!history) "" else {
        args.add(PROFILE)
        args.add(shelf.name)
        """
            UNION ALL
            SELECT p.video_id, p.updated_at, p.rowid, p.position_ms, p.duration_ms, p.completed,
                coalesce(p.search_text,lower(p.title || char(10) || p.video_id))
            FROM playback_positions p
            WHERE p.title IS NOT NULL AND p.slug IS NOT NULL AND (completed=1 OR ($RESUMABLE))
                AND NOT EXISTS (SELECT 1 FROM $TABLE s WHERE $SCOPE AND s.video_id=p.video_id)
        """
    }
    // Keep the SQL fast path for browsing. With a catalog, match each ordered key in memory
    // before counting offsets. Never bind an unbounded list of translated IDs to SQLite.
    val search = translations?.takeIf { query.isNotBlank() }
    val filters = buildString {
        when (filter) {
            WatchFilter.ALL -> Unit
            WatchFilter.UNFINISHED -> append(" AND completed=0")
            WatchFilter.COMPLETED -> append(" AND completed=1")
            WatchFilter.IN_PROGRESS -> append(" AND completed=0 AND ($RESUMABLE)")
            WatchFilter.BROWSED -> append(" AND completed=0 AND position_ms=0")
        }
        when (site) {
            Site.HANIME -> append(" AND video_id GLOB 'hanime1:*'")
            Site.R34 -> append(" AND video_id NOT GLOB 'hanime1:*'")
            null -> Unit
        }
        if (search == null && query.isNotBlank()) {
            append(" AND instr(search_text, ?) > 0")
            args.add(query.trim().lowercase())
        }
    }
    args.add((if (search == null) limit else -1).toString())
    args.add((if (search == null) offset else 0).toString())
    args.add(PROFILE)
    args.add(shelf.name)
    val needle = query.trim().lowercase()
    return rawQuery("""
        WITH candidates(video_id,stamp,seq,position_ms,duration_ms,completed,search_text) AS (
            SELECT s.video_id,
                CASE WHEN $recent THEN p.updated_at ELSE s.added_at END,
                CASE WHEN $recent THEN p.rowid ELSE s.rowid END,
                coalesce(p.position_ms,0),p.duration_ms,coalesce(p.completed,0),s.search_text
            FROM $TABLE s LEFT JOIN playback_positions p ON s.video_id=p.video_id
            WHERE s.profile=? AND s.shelf=?
            $extra
        ), page AS (
            SELECT video_id,stamp,seq,position_ms,duration_ms,completed,search_text FROM candidates
            WHERE 1=1 $filters ORDER BY stamp DESC, seq DESC, video_id LIMIT ? OFFSET ?
        )
        SELECT page.video_id, coalesce(s.title,p.title) AS title, coalesce(s.slug,p.slug) AS slug,
            coalesce(s.thumbnail_url,p.thumbnail_url) AS thumbnail_url,
            coalesce(s.duration_label,p.duration_label) AS duration_label, s.author,s.preview_url,
            s.published_label,s.rating,s.rating_votes,s.views,s.added_at,
            page.stamp,page.position_ms,page.duration_ms,page.completed,page.search_text
        FROM page LEFT JOIN $TABLE s ON s.profile=? AND s.shelf=? AND s.video_id=page.video_id
        LEFT JOIN playback_positions p ON p.video_id=page.video_id
        ORDER BY page.stamp DESC,page.seq DESC,page.video_id
    """, args.toTypedArray()).use { cursor ->
        val title = cursor.getColumnIndexOrThrow("title")
        val text = cursor.getColumnIndexOrThrow("search_text")
        var skip = if (search == null) 0 else offset
        fun number(name: String) = cursor.getLong(cursor.getColumnIndexOrThrow(name))
        buildList {
            while (size < limit && cursor.moveToNext()) {
                if (search != null && !cursor.getString(text).orEmpty().contains(needle)) {
                    val key = cursor.getString(0)
                    val origin = if (key.startsWith("hanime1:")) Site.HANIME else Site.R34
                    if (!search.matches(origin, "title", cursor.getString(title).orEmpty(), key.removePrefix("hanime1:"))) continue
                }
                if (skip > 0) {
                    skip--
                    continue
                }
                val video = cursor.video(true).copy(author = cursor.getString(cursor.getColumnIndexOrThrow("author")).orEmpty())
                val position = number("position_ms")
                val completed = number("completed") == 1L
                add(LocalEntry(video, number("stamp"), position, number("duration_ms"), completed, completed || position > 0))
            }
        }
    }
}

internal fun SQLiteDatabase.deleteLocalVideos(shelf: LocalShelf, videos: List<Video>) =
    deleteVideos(TABLE, videos, SCOPE, PROFILE, shelf.name)

internal fun SQLiteDatabase.deleteVideos(
    table: String, videos: List<Video>, where: String = "1", vararg args: String,
): Boolean {
    var changed = false
    // Stay below the SQLite bind parameter limit, within the caller’s single transaction.
    for (batch in videos.chunked(500)) {
        val ids = batch.map { it.storageId }.toTypedArray()
        val marks = ids.joinToString(",") { "?" }
        if (delete(table, "$where AND video_id IN ($marks)", arrayOf(*args, *ids)) > 0) changed = true
    }
    return changed
}

internal fun SQLiteDatabase.clearLocalVideos(shelf: LocalShelf) =
    delete(TABLE, SCOPE, arrayOf(PROFILE, shelf.name)) > 0
