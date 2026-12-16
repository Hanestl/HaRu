package com.hanestl.flule34.storage

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.edit
import com.hanestl.flule34.account.PlaylistFilter
import com.hanestl.flule34.account.PlaylistOrder
import com.hanestl.flule34.account.storedPublication
import com.hanestl.flule34.account.viewCount
import com.hanestl.flule34.*
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LocalLibrary(val id: Long, val name: String, val count: Int)
data class HistoryEntry(
    val video: Video, val positionMs: Long, val durationMs: Long,
    internal val updatedAt: Long = 0, internal val rowId: Long = 0,
)

internal const val RESUME_MIN_MS = 5_000L
private const val END_MARGIN_MS = 15_000L
private const val RESUMABLE = "position_ms >= $RESUME_MIN_MS AND " +
    "(duration_ms IS NULL OR duration_ms - position_ms > $END_MARGIN_MS)"

internal fun nowSeconds() = System.currentTimeMillis() / 1000L
internal val Video.storageId get() = if (site == Site.HANIME) "hanime1:$id" else id
internal val Video.slug get() = if (site == Site.HANIME) id else
    url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/').ifBlank { id }

internal fun <T> SQLiteDatabase.rows(sql: String, vararg args: String, row: (Cursor) -> T): List<T> =
    rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(row(cursor)) } }

private fun Cursor.text(column: String) = getString(getColumnIndexOrThrow(column)).orEmpty()
private fun Cursor.libraryPublication(anchor: String = "added_at") =
    storedPublication(text("published_label"), getLong(getColumnIndexOrThrow(anchor)))

private fun Cursor.video(library: Boolean): Video {
    val key = text("video_id")
    val site = if (key.startsWith("hanime1:")) Site.HANIME else Site.R34
    val id = key.removePrefix("hanime1:")
    val path = if (site == Site.HANIME) "/watch?v=$id" else "/video/$id/${text("slug")}/"
    return Video(site, id, text("title"), site.base.trimEnd('/') + path, text("thumbnail_url"),
        text("duration_label"), views = if (library) text("views") else "",
        preview = if (library) text("preview_url") else "",
        rating = if (library) text("rating").toIntOrNull() else null,
        ratingVotes = if (library) text("rating_votes").toIntOrNull() else null,
        publishedLabel = if (library) libraryPublication() else "")
}

// SQLiteOpenHelper only implements AutoCloseable from API 29; use needs it on older devices too.
class LocalStore internal constructor(context: Context, path: String) :
    SQLiteOpenHelper(context.applicationContext, path, null, DriftSchema.VERSION, {
        // Android’s default corruption handler deletes the DB. Leave it intact for recovery.
        throw android.database.sqlite.SQLiteDatabaseCorruptException("Cannot open local database")
    }), Closeable {
    // drift_flutter default: getApplicationDocumentsDirectory()/flule34.sqlite.
    constructor(context: Context) : this(context,
        File(context.getDir("flutter", Context.MODE_PRIVATE), "flule34.sqlite").absolutePath)
    private val app = context.applicationContext

    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
    override fun onCreate(db: SQLiteDatabase) = DriftSchema.create(db)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        DriftSchema.upgrade(db, oldVersion)

    suspend fun <T> withDb(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        block(writableDatabase)
    }

    private val revision = MutableStateFlow(0L)
    internal val libraryRevision = revision.asStateFlow()

    internal suspend fun <T> libraryTransaction(
        changed: (T) -> Boolean = { true }, block: (SQLiteDatabase) -> T,
    ): T = withDb { db ->
        // Publish after commit, before returning to a possibly cancelled picker coroutine.
        runTransaction(db, block).also { result ->
            if (changed(result)) revision.update { it + 1 }
        }
    }

    suspend fun <T> transaction(block: (SQLiteDatabase) -> T): T = withDb { runTransaction(it, block) }

    private fun <T> runTransaction(db: SQLiteDatabase, block: (SQLiteDatabase) -> T): T {
        db.beginTransactionNonExclusive()
        return try {
            val result = block(db)
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    // Enqueue before dispatching to IO, so a later read or deletion cannot pass a final save.
    private val historyLock = Mutex()
    private suspend fun <T> withHistoryDb(block: (SQLiteDatabase) -> T): T =
        historyLock.withLock { withDb(block) }

    suspend fun record(video: Video, positionMs: Long, durationMs: Long, enabled: () -> Boolean = { true }) {
        if (durationMs <= 0) return
        val position = if (durationMs - positionMs <= END_MARGIN_MS) 0L else positionMs.coerceAtLeast(0L)
        historyLock.withLock {
            if (enabled()) recordPosition(video, position, durationMs)
        }
    }

    private suspend fun recordPosition(video: Video, position: Long, durationMs: Long) {
        transaction { db ->
            // The download queue reconstructs R34 links as /video/<id>/video/. Keep the
            // last known metadata when a local copy or a restored route is less complete.
            val slug = video.slug
            val placeholder = video.site == Site.R34 && (slug == "video" || slug == video.id)
            // A singleton LEFT JOIN also emits one row on the first save. REPLACE keeps
            // the rowid tie-breaker in playback order even within a single second.
            val title = video.title.takeUnless { placeholder || it.isBlank() || it == video.id }.orEmpty()
            val thumbnail = video.thumbnail.takeUnless { placeholder || it.isBlank() }.orEmpty()
            db.execSQL("""
                INSERT OR REPLACE INTO playback_positions
                (video_id,title,slug,thumbnail_url,duration_label,position_ms,duration_ms,updated_at)
                SELECT ?,coalesce(nullif(?,''),nullif(nullif(title,''),?),?),
                    coalesce(nullif(?,''),nullif(slug,''),?),
                    coalesce(nullif(?,''),nullif(thumbnail_url,''),?),
                    coalesce(nullif(?,''),duration_label,''),?,?,?
                FROM (SELECT 1) LEFT JOIN playback_positions ON video_id=?
            """, arrayOf<Any>(video.storageId, title, video.id, video.title.ifBlank { video.id },
                if (placeholder) "" else slug, slug, thumbnail, video.thumbnail,
                video.duration.trim(), position, durationMs, nowSeconds(), video.storageId))
            if (video.preview.isNotBlank()) db.execSQL(
                "UPDATE local_library_videos SET preview_url=? WHERE video_id=? AND preview_url IS NOT ?",
                arrayOf(video.preview, video.storageId, video.preview))
        }
    }

    suspend fun position(video: Video): Long = withHistoryDb { db ->
        db.rows("""
            SELECT position_ms FROM playback_positions WHERE video_id=? AND $RESUMABLE
        """, video.storageId) { it.getLong(0) }.firstOrNull() ?: 0L
    }

    suspend fun history(
        limit: Int = Int.MAX_VALUE, offset: Int = 0, after: HistoryEntry? = null,
    ): List<HistoryEntry> = withHistoryDb { db ->
        require(limit > 0 && offset >= 0 && (after == null || offset == 0))
        // Seek from the displayed row, even if it was since removed or played again.
        val args = mutableListOf<String>()
        val boundary = if (after == null) "" else {
            args.add(after.updatedAt.toString())
            args.add(after.updatedAt.toString())
            args.add(after.rowId.toString())
            "AND updated_at <= ? AND (updated_at < ? OR rowid < ?)"
        }
        args.add(limit.toString())
        args.add(offset.toString())
        db.rows("""
            SELECT rowid AS history_row, * FROM playback_positions
            WHERE $RESUMABLE AND title IS NOT NULL AND slug IS NOT NULL $boundary
            ORDER BY updated_at DESC, rowid DESC LIMIT ? OFFSET ?
        """, *args.toTypedArray()) { cursor ->
            HistoryEntry(cursor.video(false), cursor.getLong(cursor.getColumnIndexOrThrow("position_ms")),
                cursor.getLong(cursor.getColumnIndexOrThrow("duration_ms")),
                cursor.getLong(cursor.getColumnIndexOrThrow("updated_at")),
                cursor.getLong(cursor.getColumnIndexOrThrow("history_row")))
        }
    }

    suspend fun removeHistory(video: Video) = withHistoryDb { db ->
        db.execSQL("DELETE FROM playback_positions WHERE video_id=?", arrayOf(video.storageId))
    }

    private fun SQLiteDatabase.clearPlaybackPositions() = execSQL("DELETE FROM playback_positions")

    suspend fun clearHistory() = withHistoryDb { it.clearPlaybackPositions() }

    internal suspend fun disableHistory(prefs: SharedPreferences) = withHistoryDb { db ->
        val key = "rememberPlaybackProgress"
        val enabled = prefs.getBoolean(key, true)
        try {
            check(prefs.commitChanges { it.putBoolean(key, false) })
            db.clearPlaybackPositions()
        } catch (e: Exception) {
            prefs.edit(commit = true) { putBoolean(key, enabled) }
            throw e
        }
    }

    suspend fun searchHistory(userId: String = "local"): List<String> = withDb { db ->
        db.rows("SELECT display_query FROM search_histories WHERE user_id=? ORDER BY last_searched_at DESC LIMIT 20",
            userId) { it.getString(0) }
    }

    suspend fun recordSearch(query: String, userId: String = "local") {
        val display = query.trim().ifEmpty { return }
        transaction { db ->
            db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id) VALUES (?)", arrayOf(userId))
            db.execSQL("""
                INSERT OR REPLACE INTO search_histories(user_id, normalized_query, display_query, last_searched_at)
                SELECT ?,?,?,max(?,coalesce(max(last_searched_at)+1,0)) FROM search_histories WHERE user_id=?
            """, arrayOf<Any>(userId, display.lowercase(), display, nowSeconds(), userId))
            db.execSQL("""
                DELETE FROM search_histories WHERE rowid IN (SELECT rowid FROM search_histories
                WHERE user_id=? ORDER BY last_searched_at DESC LIMIT -1 OFFSET 20)
            """, arrayOf(userId))
        }
    }

    suspend fun deleteSearch(query: String, userId: String = "local") = withDb { db ->
        db.execSQL("DELETE FROM search_histories WHERE user_id=? AND normalized_query=?",
            arrayOf(userId, query.trim().lowercase()))
    }

    suspend fun clearSearchHistory(userId: String = "local") = withDb { db ->
        db.execSQL("DELETE FROM search_histories WHERE user_id=?", arrayOf(userId))
    }

    @Volatile private var seeded = false
    suspend fun seedIfNeeded() {
        if (seeded) return
        val json = withContext(Dispatchers.IO) {
            app.assets.open("curated_libraries/v1.json").bufferedReader().use { it.readText() }
        }
        importLibraries(json, bundled = true)
        seeded = true
    }

    suspend fun libraries(): List<LocalLibrary> {
        seedIfNeeded()
        return withDb { db ->
            db.rows("""
                SELECT l.id,l.name,count(v.video_id) FROM local_libraries l
                LEFT JOIN local_library_videos v ON v.library_id=l.id GROUP BY l.id
                ORDER BY l.updated_at DESC,l.name
            """) { LocalLibrary(it.getLong(0), it.getString(1), it.getInt(2)) }
        }
    }

    suspend fun libraryIds(video: Video): Set<Long> = withDb { db ->
        db.rows("SELECT library_id FROM local_library_videos WHERE video_id=?", video.storageId) {
            it.getLong(0)
        }.toSet()
    }

    suspend fun videos(libraryId: Long, limit: Int = Int.MAX_VALUE, offset: Int = 0): List<Video> = withDb { db ->
        require(limit > 0 && offset >= 0)
        db.rows("""
            SELECT * FROM local_library_videos WHERE library_id=?
            ORDER BY added_at DESC, rowid DESC LIMIT ? OFFSET ?
        """, libraryId.toString(), limit.toString(), offset.toString()) { it.video(true) }
    }

    // Bound the SQL result for numeric-only filters. For Unicode, duration or date
    // filters, keep only the columns needed by PlaylistFilter and page the full rows by ID.
    internal suspend fun filteredVideos(
        libraryId: Long, filter: PlaylistFilter, limit: Int, offset: Int, keysOnly: Boolean,
    ): List<Video> = withDb { db ->
        val order = when (filter.order) {
            PlaylistOrder.RATING -> "score DESC, "
            PlaylistOrder.VOTES -> "votes DESC, "
            else -> ""
        }
        // Cursor.video uses toIntOrNull(): out-of-range archive values are unknown.
        val columns = if (keysOnly) "video_id,title,duration_label,views,published_label" else "*"
        db.rows("""
            SELECT * FROM (
                SELECT $columns,
                    CASE WHEN typeof(rating)='integer' AND rating BETWEEN -2147483648 AND 2147483647
                        THEN rating END AS score,
                    CASE WHEN typeof(rating_votes)='integer' AND rating_votes BETWEEN -2147483648 AND 2147483647
                        THEN rating_votes END AS votes,
                    added_at AS stamp, rowid AS seq
                FROM local_library_videos WHERE library_id=?
            ) WHERE coalesce(score,0)>=CAST(? AS INTEGER) AND coalesce(votes,0)>=CAST(? AS INTEGER)
            ORDER BY ${order}stamp DESC, seq DESC LIMIT ? OFFSET ?
        """, libraryId.toString(), filter.minRating.toString(), filter.minVotes.toString(),
            limit.toString(), offset.toString()) { row ->
            if (!keysOnly) return@rows row.video(true)
            val key = row.text("video_id")
            val site = if (key.startsWith("hanime1:")) Site.HANIME else Site.R34
            Video(site, key.removePrefix("hanime1:"), row.text("title"), "",
                duration = row.text("duration_label"), views = row.text("views"),
                rating = row.text("score").toIntOrNull(), ratingVotes = row.text("votes").toIntOrNull(),
                publishedLabel = row.libraryPublication("stamp"))
        }
    }

    internal suspend fun videosById(libraryId: Long, ids: List<String>): List<Video> = withDb { db ->
        val byId = ids.chunked(500).flatMap { batch ->
            val marks = batch.joinToString(",") { "?" }
            db.rows("SELECT * FROM local_library_videos WHERE library_id=? AND video_id IN ($marks)",
                libraryId.toString(), *batch.toTypedArray()) { it.video(true) }
        }.associateBy { it.storageId }
        ids.mapNotNull { byId[it] }
    }

    suspend fun createLibrary(name: String): Long = libraryTransaction { it.newLibrary(name) }

    suspend fun renameLibrary(id: Long, name: String) = libraryTransaction { db ->
        require(name.isNotBlank())
        db.execSQL("UPDATE local_libraries SET name=?,normalized_name=?,updated_at=? WHERE id=?",
            arrayOf<Any>(name.trim(), name.trim().lowercase(), nowSeconds(), id))
    }

    suspend fun deleteLibrary(id: Long) = libraryTransaction { db ->
        db.execSQL("""
            UPDATE curated_library_seeds SET dismissed=1 WHERE seed_key IN
            (SELECT seed_key FROM local_libraries WHERE id=?)
        """, arrayOf(id))
        db.execSQL("DELETE FROM local_libraries WHERE id=?", arrayOf(id))
    }

    suspend fun createLibraryWithVideo(name: String, video: Video) = libraryTransaction { db ->
        putLibraryVideo(db, db.newLibrary(name), video)
    }

    suspend fun addToLibrary(libraryId: Long, video: Video) = libraryTransaction { db ->
        putLibraryVideo(db, libraryId, video)
    }

    private fun putLibraryVideo(db: SQLiteDatabase, libraryId: Long, video: Video) {
        val now = nowSeconds()
        // Preserve the original anchor before a sparse re-add advances added_at on a legacy row.
        val publication = if (video.publishedLabel.isNotBlank()) storedPublication(video.publishedLabel, now)
        else db.rows("SELECT published_label,added_at FROM local_library_videos WHERE library_id=? AND video_id=?",
            libraryId.toString(), video.storageId) { it.libraryPublication() }.firstOrNull().orEmpty()
        val fields = ContentValues().apply {
            put("library_id", libraryId)
            put("video_id", video.storageId)
            put("title", video.title)
            put("slug", video.slug)
            put("added_at", now)
            if (video.thumbnail.isNotBlank()) put("thumbnail_url", video.thumbnail)
            if (video.preview.isNotBlank()) put("preview_url", video.preview)
            if (video.duration.isNotBlank()) put("duration_label", video.duration)
            if (publication.isNotBlank()) put("published_label", publication)
            video.rating?.let { put("rating", it) }
            video.ratingVotes?.let { put("rating_votes", it) }
            video.viewCount()?.let { put("views", it) }
        }
        // Update only supplied fields so sparse search results do not erase richer metadata.
        if (db.update("local_library_videos", fields, "library_id=? AND video_id=?",
                arrayOf(libraryId.toString(), video.storageId)) == 0) {
            db.insertOrThrow("local_library_videos", null, fields)
        }
        touchLibrary(db, libraryId)
    }

    private fun touchLibrary(db: SQLiteDatabase, libraryId: Long) {
        db.execSQL("UPDATE local_libraries SET updated_at=? WHERE id=?", arrayOf<Any>(nowSeconds(), libraryId))
    }

    suspend fun removeFromLibrary(libraryId: Long, video: Video) {
        libraryTransaction<Boolean>(changed = { it }) { db ->
            val count = db.delete("local_library_videos", "library_id=? AND video_id=?",
                arrayOf(libraryId.toString(), video.storageId))
            if (count > 0) touchLibrary(db, libraryId)
            count > 0
        }
    }
}

internal fun SQLiteDatabase.newLibrary(name: String, key: String? = null): Long {
    require(name.isNotBlank())
    return insertOrThrow("local_libraries", null, ContentValues().apply {
        put("name", name.trim())
        put("normalized_name", name.trim().lowercase())
        put("seed_key", key)
    })
}
