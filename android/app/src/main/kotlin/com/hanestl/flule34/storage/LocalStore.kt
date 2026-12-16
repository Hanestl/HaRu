package com.hanestl.flule34.storage

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.hanestl.flule34.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LocalLibrary(val id: Long, val name: String, val count: Int)
data class HistoryEntry(val video: Video, val positionMs: Long, val durationMs: Long)

private const val RESUME_MIN_MS = 5_000L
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
        publishedLabel = if (library) text("published_label") else "")
}

class LocalStore internal constructor(context: Context, path: String) :
    SQLiteOpenHelper(context.applicationContext, path, null, DriftSchema.VERSION, {
        // Android’s default corruption handler deletes the DB. Leave it intact for recovery.
        throw android.database.sqlite.SQLiteDatabaseCorruptException("Cannot open local database")
    }) {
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

    suspend fun <T> transaction(block: (SQLiteDatabase) -> T): T = withDb { db ->
        db.beginTransactionNonExclusive()
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    suspend fun record(video: Video, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) return
        val position = if (durationMs - positionMs <= END_MARGIN_MS) 0L else positionMs.coerceAtLeast(0L)
        transaction { db ->
            db.execSQL("""
                INSERT OR REPLACE INTO playback_positions
                (video_id,title,slug,thumbnail_url,duration_label,position_ms,duration_ms,updated_at)
                VALUES (?,?,?,?,?,?,?,?)
            """, arrayOf<Any>(video.storageId, video.title, video.slug, video.thumbnail, video.duration,
                position, durationMs, nowSeconds()))
            if (video.preview.isNotBlank()) db.execSQL(
                "UPDATE local_library_videos SET preview_url=? WHERE video_id=? AND preview_url IS NOT ?",
                arrayOf(video.preview, video.storageId, video.preview))
        }
    }

    suspend fun position(video: Video): Long = withDb { db ->
        db.rows("""
            SELECT position_ms FROM playback_positions WHERE video_id=? AND $RESUMABLE
        """, video.storageId) { it.getLong(0) }.firstOrNull() ?: 0L
    }

    suspend fun history(limit: Int = Int.MAX_VALUE, offset: Int = 0): List<HistoryEntry> = withDb { db ->
        require(limit > 0 && offset >= 0)
        db.rows("""
            SELECT * FROM playback_positions WHERE $RESUMABLE AND title IS NOT NULL AND slug IS NOT NULL
            ORDER BY updated_at DESC, rowid DESC LIMIT ? OFFSET ?
        """, limit.toString(), offset.toString()) { cursor ->
            HistoryEntry(cursor.video(false), cursor.getLong(cursor.getColumnIndexOrThrow("position_ms")),
                cursor.getLong(cursor.getColumnIndexOrThrow("duration_ms")))
        }
    }

    suspend fun removeHistory(video: Video) = withDb { db ->
        db.execSQL("DELETE FROM playback_positions WHERE video_id=?", arrayOf(video.storageId))
    }

    suspend fun clearHistory() = withDb { it.execSQL("DELETE FROM playback_positions") }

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

    suspend fun createLibrary(name: String): Long = withDb { it.newLibrary(name) }

    suspend fun renameLibrary(id: Long, name: String) = withDb { db ->
        require(name.isNotBlank())
        db.execSQL("UPDATE local_libraries SET name=?,normalized_name=?,updated_at=? WHERE id=?",
            arrayOf<Any>(name.trim(), name.trim().lowercase(), nowSeconds(), id))
    }

    suspend fun deleteLibrary(id: Long) = transaction { db ->
        db.execSQL("""
            UPDATE curated_library_seeds SET dismissed=1 WHERE seed_key IN
            (SELECT seed_key FROM local_libraries WHERE id=?)
        """, arrayOf(id))
        db.execSQL("DELETE FROM local_libraries WHERE id=?", arrayOf(id))
    }

    suspend fun createLibraryWithVideo(name: String, video: Video) = transaction { db ->
        putLibraryVideo(db, db.newLibrary(name), video)
    }

    suspend fun addToLibrary(libraryId: Long, video: Video) = transaction { db ->
        putLibraryVideo(db, libraryId, video)
    }

    private fun putLibraryVideo(db: SQLiteDatabase, libraryId: Long, video: Video) {
        val fields = ContentValues().apply {
            put("library_id", libraryId)
            put("video_id", video.storageId)
            put("title", video.title)
            put("slug", video.slug)
            put("added_at", nowSeconds())
            if (video.thumbnail.isNotBlank()) put("thumbnail_url", video.thumbnail)
            if (video.preview.isNotBlank()) put("preview_url", video.preview)
            if (video.duration.isNotBlank()) put("duration_label", video.duration)
            if (video.publishedLabel.isNotBlank()) put("published_label", video.publishedLabel)
            video.rating?.let { put("rating", it) }
            video.ratingVotes?.let { put("rating_votes", it) }
            video.views.replace(",", "").toLongOrNull()?.let { put("views", it) }
        }
        // Update only supplied fields so sparse search results do not erase richer metadata.
        if (db.update("local_library_videos", fields, "library_id=? AND video_id=?",
                arrayOf(libraryId.toString(), video.storageId)) == 0) {
            db.insertOrThrow("local_library_videos", null, fields)
        }
        db.execSQL("UPDATE local_libraries SET updated_at=? WHERE id=?", arrayOf<Any>(nowSeconds(), libraryId))
    }

    suspend fun removeFromLibrary(libraryId: Long, video: Video) = withDb { db ->
        db.execSQL("DELETE FROM local_library_videos WHERE library_id=? AND video_id=?",
            arrayOf<Any>(libraryId, video.storageId))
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
