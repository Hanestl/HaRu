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
import com.hanestl.flule34.translate.TranslationQuery
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class LocalLibrary(
    val id: Long, val name: String, val count: Int,
    val isDefault: Boolean = false,
)
data class HistoryEntry(
    val video: Video, val positionMs: Long, val durationMs: Long,
    internal val updatedAt: Long = 0, internal val rowId: Long = 0,
)

internal const val RESUME_MIN_MS = 5_000L
private const val END_MARGIN_MS = 15_000L
internal const val RESUMABLE = "position_ms >= $RESUME_MIN_MS AND " +
    "(duration_ms IS NULL OR duration_ms - position_ms > min($END_MARGIN_MS, duration_ms / 4))"

// Public metadata only: never archive signed links, per-request tokens or arbitrary external URLs.
internal fun Video.replacementCover(fresh: Video): String? {
    if (storageId != fresh.storageId || thumbnail == fresh.thumbnail) return null
    val cover = fresh.thumbnail.toHttpUrlOrNull() ?: return null
    val host = site.base.removePrefix("https://")
    if (!cover.isHttps || cover.port != 443 || cover.username.isNotEmpty() || cover.password.isNotEmpty() ||
        cover.query != null || cover.fragment != null || cover.encodedPath == "/") return null
    if (cover.host != host && !cover.host.endsWith(".$host") &&
        !(site == Site.HANIME && cover.host == "vdownload.hembed.com")) return null
    return cover.toString()
}

internal fun nowSeconds() = System.currentTimeMillis() / 1000L
internal val Video.storageId get() = if (site == Site.HANIME) "hanime1:$id" else id
internal val Video.slug get() = if (site == Site.HANIME) id else
    url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/').ifBlank { id }

internal fun <T> SQLiteDatabase.rows(sql: String, vararg args: String, row: (Cursor) -> T): List<T> =
    rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(row(cursor)) } }

private fun Cursor.text(column: String) = getString(getColumnIndexOrThrow(column)).orEmpty()
private fun Cursor.libraryPublication(anchor: String = "added_at") =
    storedPublication(text("published_label"), getLong(getColumnIndexOrThrow(anchor)))

internal fun Cursor.video(library: Boolean): Video {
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
    internal fun bundledFolderName(name: String) =
        ((app as? HaruApp)?.localizedContext() ?: app).getString(R.string.shelves_preset_name, name)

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

    private val localLock = Mutex()
    private val localChanges = MutableStateFlow(0L)
    val localRevision = localChanges.asStateFlow()
    private val visits = MutableStateFlow(0L)
    private val later = MutableStateFlow(0L)
    private val membership = MutableStateFlow(0L)
    internal val laterMembershipRevision = membership.asStateFlow()
    internal fun shelfRevision(shelf: LocalShelf) =
        (if (shelf == LocalShelf.BROWSE) visits else later).asStateFlow()

    private val sessions = PlaybackHistories()
    internal fun playbackHistory(video: Video) = sessions.open(video)

    // Progress is joined onto both lists, but never changes the bookmark button.
    private enum class Change { VISIT, MEMBERSHIP, PROGRESS }
    private fun publish(change: Change, affectsLater: Boolean = true) {
        localChanges.update { it + 1 }
        if (change != Change.MEMBERSHIP) visits.update { it + 1 }
        if (change == Change.MEMBERSHIP) membership.update { it + 1 }
        if (change != Change.VISIT && affectsLater) later.update { it + 1 }
    }

    // Queue mutations before dispatch to IO. Even if the caller is cancelled on the
    // way back, a committed change must still invalidate the UI.
    private suspend fun changeLocal(
        change: Change, progress: Video? = null, committed: () -> Unit = {},
        block: (SQLiteDatabase) -> Boolean,
    ) {
        localLock.withLock {
            withDb { db ->
                var affectsLater = true
                val changed = runTransaction(db) {
                    val result = block(it)
                    if (result && progress != null) affectsLater = it.hasLocalVideo(LocalShelf.LATER, progress)
                    result
                }
                committed()
                if (changed) publish(change, affectsLater)
            }
        }
    }

    suspend fun containsLocal(shelf: LocalShelf, video: Video): Boolean =
        withDb { it.hasLocalVideo(shelf, video) }

    suspend fun setLocal(shelf: LocalShelf, video: Video, enabled: Boolean) = changeLocal(
        if (shelf == LocalShelf.LATER) Change.MEMBERSHIP else Change.VISIT,
    ) { db ->
        if (enabled) db.addLocalVideo(shelf, video) else db.deleteLocalVideos(shelf, listOf(video))
    }

    suspend fun recordVisit(video: Video, enabled: () -> Boolean) = changeLocal(Change.VISIT) { db ->
        enabled() && db.addLocalVideo(LocalShelf.BROWSE, video, revisit = true)
    }

    suspend fun localVideos(
        shelf: LocalShelf, query: String = "", site: Site? = null, limit: Int = 50, offset: Int = 0,
        filter: WatchFilter = WatchFilter.ALL,
    ): List<LocalEntry> = withHistoryDb { it.readLocalVideos(shelf, query, site, limit, offset, filter) }

    internal suspend fun searchLocalVideos(
        shelf: LocalShelf, translations: TranslationQuery, site: Site?, limit: Int, offset: Int, filter: WatchFilter,
    ): List<LocalEntry> = withHistoryDb {
        it.readLocalVideos(shelf, translations.query, site, limit, offset, filter, translations)
    }

    suspend fun removeLocal(shelf: LocalShelf, videos: List<Video>) = historyLock.withLock {
        changeLocal(if (shelf == LocalShelf.BROWSE) Change.PROGRESS else Change.MEMBERSHIP,
            committed = { if (shelf == LocalShelf.BROWSE) sessions.invalidate(videos) }) { db ->
            val changed = db.deleteLocalVideos(shelf, videos)
            (shelf == LocalShelf.BROWSE && db.deleteVideos("playback_positions", videos)) || changed
        }
    }

    // Privacy settings clear these sources separately. History management removes both.
    suspend fun clearVisits() = changeLocal(Change.VISIT) { it.clearLocalVideos(LocalShelf.BROWSE) }

    suspend fun clearLocal(shelf: LocalShelf) = historyLock.withLock {
        changeLocal(if (shelf == LocalShelf.BROWSE) Change.PROGRESS else Change.MEMBERSHIP,
            committed = { if (shelf == LocalShelf.BROWSE) sessions.invalidate() }) { db ->
            val changed = db.clearLocalVideos(shelf)
            (shelf == LocalShelf.BROWSE && db.delete("playback_positions", null, null) > 0) || changed
        }
    }

    suspend fun clearCompletedLater() = historyLock.withLock {
        changeLocal(Change.MEMBERSHIP) { db ->
            db.delete("local_shelf_videos", "profile=? AND shelf=? AND video_id IN " +
                "(SELECT video_id FROM playback_positions WHERE completed=1)",
                arrayOf("local", LocalShelf.LATER.name)) > 0
        }
    }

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
        historyLock.withLock {
            changeLocal(Change.PROGRESS, video) { db ->
                if (!enabled() || positionMs <= 0) return@changeLocal false
                // Near-end resume points are discarded. For short clips, merely starting
                // playback is not evidence that the viewer reached the end.
                val completed = durationMs - positionMs <= minOf(END_MARGIN_MS, durationMs / 4)
                val resume = if (completed) 0L else positionMs
                recordPosition(db, video, resume, durationMs, completed)
                true
            }
        }
    }

    suspend fun markCompleted(videos: List<Video>, completed: Boolean, enabled: () -> Boolean = { true }) =
        historyLock.withLock {
            val edited = mutableListOf<Video>()
            changeLocal(Change.PROGRESS, committed = { sessions.invalidate(edited) }) { db ->
                check(enabled())
                for (video in videos.distinctBy { it.storageId }) {
                    if (completed) {
                        recordPosition(db, video, 0, 0, true)
                        edited.add(video)
                    } else if (db.delete("playback_positions", "video_id=? AND completed=1",
                            arrayOf(video.storageId)) > 0) edited.add(video)
                }
                edited.isNotEmpty()
            }
        }

    private fun recordPosition(db: SQLiteDatabase, video: Video, position: Long, durationMs: Long, completed: Boolean) {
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
            (video_id,title,slug,thumbnail_url,duration_label,position_ms,duration_ms,updated_at,completed,search_text)
            SELECT ?,coalesce(nullif(?,''),nullif(nullif(title,''),?),?),
                coalesce(nullif(?,''),nullif(slug,''),?),
                coalesce(nullif(?,''),nullif(thumbnail_url,''),?),
                coalesce(nullif(?,''),duration_label,''),?,coalesce(nullif(?,0),duration_ms),?,?,
                coalesce(nullif(?,''),search_text,?)
            FROM (SELECT 1) LEFT JOIN playback_positions ON video_id=?
        """, arrayOf<Any>(video.storageId, title, video.id, video.title.ifBlank { video.id },
            if (placeholder) "" else slug, slug, thumbnail, video.thumbnail,
            video.duration.trim(), position, durationMs, nowSeconds(), if (completed) 1 else 0,
            if (title.isBlank()) "" else listOf(title, video.author, video.id).joinToString("\n").lowercase(),
            (video.title + "\n" + video.id).lowercase(), video.storageId))
        if (video.preview.isNotBlank()) db.execSQL(
            "UPDATE local_library_videos SET preview_url=? WHERE video_id=? AND preview_url IS NOT ?",
            arrayOf(video.preview, video.storageId, video.preview))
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
        val removed = db.delete("playback_positions", "video_id=?", arrayOf(video.storageId))
        sessions.invalidate(listOf(video))
        if (removed > 0) publish(Change.PROGRESS)
    }

    private fun SQLiteDatabase.clearPlaybackPositions() {
        val removed = delete("playback_positions", null, null)
        sessions.invalidate()
        if (removed > 0) publish(Change.PROGRESS)
    }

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

    suspend fun recordSearch(query: String, userId: String = "local", enabled: () -> Boolean = { true }) {
        val display = query.trim().ifEmpty { return }
        transaction { db ->
            if (!enabled()) return@transaction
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

    internal val defaultFolderName: String
        get() = ((app as? HaruApp)?.localizedContext() ?: app).getString(R.string.local_default_folder_name)

    suspend fun libraries(): List<LocalLibrary> {
        seedIfNeeded()
        return withDb { db ->
            db.rows("""
                SELECT l.id,l.name,count(v.video_id),l.is_default FROM local_libraries l
                LEFT JOIN local_library_videos v ON v.library_id=l.id GROUP BY l.id
                ORDER BY l.is_default DESC,l.updated_at DESC,l.name
            """) {
                val pinned = it.getInt(3) == 1
                LocalLibrary(it.getLong(0), if (pinned) defaultFolderName else it.getString(1),
                    it.getInt(2), isDefault = pinned)
            }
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

    internal suspend fun videosById(libraryId: Long, ids: List<String>): List<Video> =
        withDb { db -> videosByKey(db, libraryId, ids) }

    private fun videosByKey(db: SQLiteDatabase, libraryId: Long, ids: List<String>): List<Video> {
        val byId = ids.chunked(500).flatMap { batch ->
            val marks = batch.joinToString(",") { "?" }
            db.rows("SELECT * FROM local_library_videos WHERE library_id=? AND video_id IN ($marks)",
                libraryId.toString(), *batch.toTypedArray()) { it.video(true) }
        }.associateBy { it.storageId }
        return ids.mapNotNull { byId[it] }
    }

    // Compare-and-set: never recreate removed entries or overwrite a more recent edit/import.
    internal suspend fun repairFolderCover(original: Video, fresh: Video, privateMode: () -> Boolean) {
        val cover = original.replacementCover(fresh) ?: return
        libraryTransaction(changed = { it > 0 }) { db ->
            if (privateMode()) return@libraryTransaction 0
            val data = ContentValues().apply {
                put("thumbnail_url", cover)
                if (original.duration.isBlank() && fresh.duration.isNotBlank()) put("duration_label", fresh.duration)
            }
            db.update("local_library_videos", data,
                "video_id=? AND coalesce(thumbnail_url,'')=? AND coalesce(duration_label,'')=?",
                arrayOf(original.storageId, original.thumbnail, original.duration))
        }
    }

    suspend fun createLibrary(name: String): Long = libraryTransaction {
        require(!name.trim().equals(defaultFolderName, ignoreCase = true))
        it.newLibrary(name)
    }

    private fun requireMutableFolder(db: SQLiteDatabase, id: Long) {
        require(db.rows("SELECT is_default FROM local_libraries WHERE id=?", id.toString()) { it.getInt(0) }
            .singleOrNull() == 0)
    }

    suspend fun renameLibrary(id: Long, name: String) = libraryTransaction { db ->
        requireMutableFolder(db, id)
        require(name.isNotBlank() && !name.trim().equals(defaultFolderName, ignoreCase = true))
        db.execSQL("UPDATE local_libraries SET name=?,normalized_name=?,updated_at=? WHERE id=?",
            arrayOf<Any>(name.trim(), name.trim().lowercase(), nowSeconds(), id))
    }

    suspend fun deleteLibrary(id: Long) = libraryTransaction { db ->
        requireMutableFolder(db, id)
        db.execSQL("""
            UPDATE curated_library_seeds SET dismissed=1 WHERE seed_key IN
            (SELECT seed_key FROM local_libraries WHERE id=?)
        """, arrayOf(id))
        db.execSQL("DELETE FROM local_libraries WHERE id=?", arrayOf(id))
    }

    suspend fun createLibraryWithVideo(name: String, video: Video) = libraryTransaction { db ->
        require(!name.trim().equals(defaultFolderName, ignoreCase = true))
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

    // Commit just the delta: a concurrent change to an unrelated folder must not be undone.
    suspend fun updateMembership(video: Video, add: Set<Long>, remove: Set<Long>) {
        require(add.intersect(remove).isEmpty())
        libraryTransaction<Boolean>(changed = { it }) { db ->
            val removed = remove.map { id -> removeRows(db, id, listOf(video)) }.any { it }
            addRows(db, add, listOf(video)) || removed
        }
    }

    suspend fun addToFolders(ids: Set<Long>, videos: List<Video>) {
        require(ids.isNotEmpty())
        libraryTransaction<Boolean>(changed = { it }) { db -> addRows(db, ids, videos) }
    }

    private fun addRows(db: SQLiteDatabase, ids: Set<Long>, videos: List<Video>): Boolean {
        var changed = false
        val unique = videos.distinctBy { it.storageId }
        for (id in ids) {
            for (batch in unique.chunked(500)) {
                val existing = db.rows("SELECT video_id FROM local_library_videos WHERE library_id=? " +
                    "AND video_id IN (${batch.joinToString { "?" }})", id.toString(),
                    *batch.map { it.storageId }.toTypedArray()) { it.getString(0) }.toSet()
                for (video in batch) if (video.storageId !in existing) {
                    putLibraryVideo(db, id, video)
                    changed = true
                }
            }
        }
        return changed
    }

    suspend fun transferToFolder(id: Long, targetId: Long, videos: List<Video>, move: Boolean) {
        require(id != targetId)
        libraryTransaction<Boolean>(changed = { it }) { db ->
            val members = videosByKey(db, id, videos.distinctBy { it.storageId }.map { it.storageId })
            check(members.size == videos.map { it.storageId }.toSet().size)
            val added = addRows(db, setOf(targetId), members)
            (move && removeRows(db, id, members)) || added
        }
    }

    suspend fun clearFolder(id: Long) {
        libraryTransaction<Boolean>(changed = { it }) { db ->
            val cleared = db.delete("local_library_videos", "library_id=?", arrayOf(id.toString())) > 0
            if (cleared) touchLibrary(db, id)
            cleared
        }
    }

    suspend fun removeFromLibrary(libraryId: Long, video: Video) = removeFromFolder(libraryId, listOf(video))

    suspend fun removeFromFolder(id: Long, videos: List<Video>) {
        libraryTransaction<Boolean>(changed = { it }) { db -> removeRows(db, id, videos) }
    }

    private fun removeRows(db: SQLiteDatabase, id: Long, videos: List<Video>): Boolean {
        val removed = db.deleteVideos("local_library_videos", videos, "library_id=?", id.toString())
        if (removed) touchLibrary(db, id)
        return removed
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
