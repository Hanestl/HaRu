package com.hanestl.flule34.storage

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.PlaylistFilter
import com.hanestl.flule34.account.PlaylistOrder
import com.hanestl.flule34.searchOwner
import com.hanestl.flule34.player.disablePlaybackHistory
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalStoreTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val video = Video(Site.R34, "42", "Example", "https://rule34video.com/video/42/example/")
    private val other = Video(Site.HANIME, "42", "Second", "https://hanime1.me/watch?v=42")

    private fun isolated(block: suspend (LocalStore) -> Unit) {
        val file = File.createTempFile("local-test-", ".sqlite", context.cacheDir)
        try {
            LocalStore(context, file.absolutePath).use { store -> runBlocking { block(store) } }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test fun coverRepairRespectsPrivacyConcurrentChangesAndCrossSiteFolderMembers() = isolated { store ->
        val first = store.createLibrary("Cover A")
        val second = store.createLibrary("Cover B")
        val old = video.copy(thumbnail = "https://rule34video.com/old.jpg")
        val fresh = old.copy(thumbnail = "https://rule34video.com/new.jpg", duration = "02:00")
        store.addToFolders(setOf(first, second), listOf(old, other))
        store.removeFromFolder(first, listOf(old))
        store.repairFolderCover(old, fresh) { true }
        assertEquals(old.thumbnail, store.videos(second).single { it.site == Site.R34 }.thumbnail)
        store.repairFolderCover(old, fresh) { false }
        store.repairFolderCover(old, old.copy(thumbnail = "https://rule34video.com/expired.jpg")) { false }
        assertEquals(listOf(other.storageId), store.videos(first).map { it.storageId })
        val saved = store.videos(second).single { it.site == Site.R34 }
        assertEquals(fresh.thumbnail, saved.thumbnail)
        assertEquals(fresh.duration, saved.duration)
        assertEquals(other.thumbnail, store.videos(second).single { it.site == Site.HANIME }.thumbnail)
    }

    @Test fun sameNumericIdOnDifferentSitesKeepsSearchHistorySeparate() = isolated { store ->
        val r34 = checkNotNull(Site.R34.searchOwner("42"))
        val hanime = checkNotNull(Site.HANIME.searchOwner("42"))
        assertEquals("42", r34)
        assertNull(Site.HANIME.searchOwner(""))
        assertNull(Site.R34.searchOwner(hanime))
        store.recordSearch("first", r34)
        store.recordSearch("second", hanime)
        store.recordSearch("third", "43")
        assertEquals(listOf("second"), store.searchHistory(hanime))
        store.clearSearchHistory(hanime)
        assertTrue(store.searchHistory(hanime).isEmpty())
        assertEquals(listOf("first"), store.searchHistory(r34))
        assertEquals(listOf("third"), store.searchHistory("43"))
    }

    @Test fun disablingProgressRollsBackOnFailureAndPreservesSearchRecords() = isolated { store ->
        val name = "progress-${java.util.UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
        try {
            store.record(video, 6000, 60000)
            store.record(other, 9000, 60000)
            store.recordSearch("keep", "42")
            store.withDb { it.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON playback_positions BEGIN SELECT RAISE(ABORT, 'test'); END") }
            assertTrue(runCatching { disablePlaybackHistory(prefs, store) }.isFailure)
            assertTrue(prefs.getBoolean("rememberPlaybackProgress", false))
            assertEquals(2, store.history().size)
            store.withDb { it.execSQL("DROP TRIGGER reject_delete") }
            disablePlaybackHistory(prefs, store)
            assertFalse(prefs.getBoolean("rememberPlaybackProgress", true))
            assertEquals(0L, store.position(video))
            assertEquals(0L, store.position(other))
            assertEquals(listOf("keep"), store.searchHistory("42"))
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun upgradeV1PreservesDownloadsAndMergesProgressByLatestWrite() = isolated { store ->
        SQLiteDatabase.openOrCreateDatabase(store.databaseName!!, null).use { db ->
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS user_accounts (
                    user_id TEXT NOT NULL,
                    display_name TEXT,
                    avatar_url TEXT,
                    created_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    last_authenticated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    PRIMARY KEY (user_id)
                )
            """)
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS playback_positions (
                    user_id TEXT NOT NULL REFERENCES user_accounts(user_id) ON DELETE CASCADE,
                    video_id TEXT NOT NULL,
                    position_ms INTEGER NOT NULL DEFAULT (0),
                    duration_ms INTEGER,
                    updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    PRIMARY KEY (user_id, video_id)
                )
            """)
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS download_records (
                    id TEXT NOT NULL,
                    user_id TEXT NOT NULL REFERENCES user_accounts(user_id) ON DELETE CASCADE,
                    video_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    quality TEXT NOT NULL,
                    state TEXT NOT NULL,
                    task_id TEXT,
                    file_path TEXT,
                    bytes_downloaded INTEGER NOT NULL DEFAULT (0),
                    total_bytes INTEGER,
                    error_message TEXT,
                    created_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    completed_at INTEGER,
                    PRIMARY KEY (id),
                    UNIQUE (user_id, video_id, quality)
                )
            """)
            db.execSQL("INSERT INTO user_accounts(user_id) VALUES ('A'),('B')")
            db.execSQL("""
                INSERT INTO playback_positions(user_id,video_id,position_ms,updated_at)
                VALUES ('A','42',11000,10),('B','42',9000,10),('A','43',15000,11),('B','43',8000,10)
            """)
            db.execSQL("""
                INSERT INTO download_records(id,user_id,video_id,title,quality,state)
                VALUES ('task','A','42','Title','720p','complete')
            """)
            db.version = 1
        }
        val db = store.writableDatabase
        assertEquals(16, db.version)
        assertEquals(9000L, store.position(video))
        assertEquals(15000L, store.position(video.copy(id = "43")))
        assertEquals("complete", db.rows("SELECT state,thumbnail_url,file_name FROM download_records") { it.getString(0) }.single())
        db.execSQL("DELETE FROM user_accounts")
        assertEquals(9000L, store.position(video))
        assertTrue(db.rows("SELECT id FROM download_records") { it.getString(0) }.isEmpty())
        assertTrue(db.rows("PRAGMA foreign_key_check") { it.getString(0) }.isEmpty())
    }

    @Test fun upgradeV12RetainsAllTranslationKindsAndIntroducesSiteKeys() = isolated { store ->
        SQLiteDatabase.openOrCreateDatabase(store.databaseName!!, null).use { db ->
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS translation_overrides (
                    kind TEXT NOT NULL,
                    canonical_name TEXT NOT NULL,
                    source_text TEXT,
                    video_slug TEXT,
                    translation TEXT NOT NULL,
                    updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    PRIMARY KEY (kind, canonical_name)
                )
            """)
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS learned_translations (
                    kind TEXT NOT NULL,
                    canonical_name TEXT NOT NULL,
                    source_text TEXT NOT NULL,
                    translation TEXT NOT NULL,
                    provider_id TEXT,
                    provider_name TEXT,
                    video_slug TEXT,
                    created_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    PRIMARY KEY (kind, canonical_name)
                )
            """)
            db.execSQL("""
                CREATE TABLE IF NOT EXISTS built_in_translation_states (
                    kind TEXT NOT NULL,
                    canonical_name TEXT NOT NULL,
                    introduced_pack_version INTEGER NOT NULL,
                    protect_existing_learned INTEGER NOT NULL DEFAULT (0) CHECK (protect_existing_learned IN (0, 1)),
                    updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                    PRIMARY KEY (kind, canonical_name)
                )
            """)
            db.execSQL("INSERT INTO translation_overrides(kind,canonical_name,translation) VALUES ('tag','a','旧')")
            db.execSQL("""
                INSERT INTO learned_translations(kind,canonical_name,source_text,translation,provider_id)
                VALUES ('tag','b','B','译文','provider')
            """)
            db.execSQL("""
                INSERT INTO built_in_translation_states(kind,canonical_name,introduced_pack_version,protect_existing_learned)
                VALUES ('tag','b',4,1)
            """)
            db.version = 12
        }
        val db = store.writableDatabase
        val filter = "WHERE site_id='rule34video' AND source_language='en' AND target_language='zh-Hans'"
        assertEquals("旧", db.rows("SELECT translation FROM translation_overrides $filter") { it.getString(0) }.single())
        assertEquals("provider", db.rows("SELECT provider_id FROM learned_translations $filter") { it.getString(0) }.single())
        assertEquals(1, db.rows("SELECT protect_existing_learned FROM built_in_translation_states $filter") { it.getInt(0) }.single())
        assertEquals(1, db.rows("PRAGMA index_list(local_library_videos)") { it.getString(1) }
            .count { it == "idx_local_library_videos_video_id" })
    }

    private fun driftStatements(version: Int): List<String> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val lines = assets.open("drift_versions.sql").bufferedReader().use { it.readLines() }
        return lines.drop(1).chunked(2).mapNotNull { (range, sql) ->
            val (first, last) = range.removePrefix("-- ").split("..").map { it.toInt() }
            sql.takeIf { version in first..last }
        }
    }

    private fun structure(db: SQLiteDatabase): Map<String, Set<String>> {
        val names = db.rows("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'") { it.getString(0) }
        val result = names.associateWith { table ->
            db.rows("PRAGMA table_info($table)") { "${it.getString(1)}:${it.getString(2)}:${it.getInt(3)}:${it.getInt(5)}" }.toSet()
        }
        return result + ("indexes" to db.rows("SELECT name FROM sqlite_master WHERE type='index' AND name LIKE 'idx_%'") { it.getString(0) }.toSet())
    }

    @Test fun everyDriftVersionUpgradesToV16WithOnlyExpectedAdditions() {
        val legacy = SQLiteDatabase.create(null).use { db ->
            driftStatements(14).forEach { db.execSQL(it) }
            structure(db)
        }
        val expected = SQLiteDatabase.create(null).use { db ->
            DriftSchema.create(db)
            structure(db)
        }
        assertEquals(legacy.keys + "local_shelf_videos", expected.keys)
        for ((name, fields) in legacy) {
            val additions = when (name) {
                "indexes" -> setOf("idx_local_shelf_order", "idx_default_folder")
                "local_libraries" -> setOf("is_default:INTEGER:1:0")
                "playback_positions" -> setOf("completed:INTEGER:1:0", "search_text:TEXT:0:0")
                else -> emptySet()
            }
            assertEquals(name, fields + additions, expected[name])
        }
        for (version in 1..14) isolated { store ->
            SQLiteDatabase.openOrCreateDatabase(store.databaseName!!, null).use { db ->
                driftStatements(version).forEach { db.execSQL(it) }
                db.execSQL("INSERT INTO user_accounts(user_id) VALUES ('A')")
                val owner = if (version < 8) "user_id," else ""
                val account = if (version < 8) "'A'," else ""
                db.execSQL("INSERT INTO playback_positions(${owner}video_id,position_ms,duration_ms) VALUES (${account}'42',9000,60000)")
                db.execSQL("""INSERT INTO download_records(id,user_id,video_id,title,quality,state)
                    VALUES ('task','A','42','Title','720p','complete')""")
                if (version >= 4) {
                    db.execSQL("INSERT INTO local_libraries(id,name,normalized_name) VALUES (7,'Old','old')")
                    db.execSQL("INSERT INTO local_library_videos(library_id,video_id,title,slug) VALUES (7,'42','Example','example')")
                }
                if (version >= 9) db.execSQL("INSERT INTO translation_overrides(kind,canonical_name,translation) VALUES ('tag','sample','test')")
                db.version = version
            }
            val db = store.writableDatabase
            val label = "Drift v$version"
            assertEquals(label, 16, db.version)
            assertEquals(label, expected, structure(db))
            assertEquals(label, 1, db.rows("SELECT id FROM local_libraries WHERE is_default=1") { it.getLong(0) }.size)
            assertTrue(label, store.localVideos(LocalShelf.LATER).isEmpty())
            assertTrue(label, store.localVideos(LocalShelf.BROWSE, filter = WatchFilter.BROWSED).isEmpty())
            assertEquals(label, 9000L, store.position(video))
            assertEquals(label, "complete", db.rows("SELECT state FROM download_records") { it.getString(0) }.single())
            if (version >= 4) assertEquals(label, video, store.videos(7).single())
            if (version >= 9) assertEquals(label, "test", db.rows("SELECT translation FROM translation_overrides WHERE site_id='rule34video'") { it.getString(0) }.single())
            assertTrue(label, db.rows("PRAGMA foreign_key_check") { it.getString(0) }.isEmpty())
            assertEquals(label, "ok", db.rows("PRAGMA integrity_check") { it.getString(0) }.single())
        }
    }

    @Test fun openExistingDriftV14AndPreserveLibraryMetadata() = isolated { store ->
        SQLiteDatabase.openOrCreateDatabase(store.databaseName!!, null).use { db ->
            driftStatements(14).forEach { db.execSQL(it) }
            db.execSQL("INSERT INTO user_accounts(user_id) VALUES ('A')")
            db.execSQL("INSERT INTO playback_positions(video_id,position_ms,duration_ms) VALUES ('42',9000,60000)")
            db.execSQL("""INSERT INTO download_records(id,user_id,video_id,title,quality,state)
                VALUES ('task','A','42','Example','720p','complete')""")
            db.execSQL("INSERT INTO local_libraries(id,name,normalized_name) VALUES (7,'Old','old')")
            db.execSQL("""INSERT INTO local_library_videos
                (library_id,video_id,title,slug,rating,rating_votes,published_label)
                VALUES (7,'42','Example','example',91,137,'2025-01-02')""")
            db.version = 14
        }
        val expected = video.copy(rating = 91, ratingVotes = 137, publishedLabel = "2025-01-02")
        assertEquals(expected, store.videos(7).single())
        assertEquals(9000L, store.position(video))
        store.addToLibrary(7, video)
        assertEquals(expected, store.videos(7).single())
        val updated = expected.copy(rating = 95, ratingVotes = 150, publishedLabel = "2025-01-03")
        store.addToLibrary(7, updated)
        store.addToLibrary(7, other)
        store.close()
        val rows = store.videos(7).associateBy { it.site }
        assertEquals(updated, rows[Site.R34])
        assertEquals(other, rows[Site.HANIME])
        val db = store.writableDatabase
        assertEquals(16, db.version)
        assertEquals("complete", db.rows("SELECT state FROM download_records WHERE id='task'") { it.getString(0) }.single())
        assertTrue(db.rows("PRAGMA foreign_key_check") { it.getString(0) }.isEmpty())
    }

    @Test fun v15MovesFavoritesToPinnedFolderButNeverInfersCompletionOrRewritesExistingFolders() = isolated { store ->
        SQLiteDatabase.openOrCreateDatabase(store.databaseName!!, null).use { db ->
            driftStatements(14).forEach { db.execSQL(it) }
            db.execSQL("INSERT INTO local_libraries(id,name,normalized_name) VALUES (7,?,?)",
                arrayOf(store.defaultFolderName, store.defaultFolderName.lowercase()))
            db.execSQL("INSERT INTO local_library_videos(library_id,video_id,title,slug) VALUES (7,'42','Example','example')")
            db.execSQL("INSERT INTO playback_positions(video_id,title,slug,position_ms,duration_ms) VALUES ('42','Example','example',0,60000)")
            db.execSQL("""
                CREATE TABLE local_shelf_videos (
                    profile TEXT NOT NULL,shelf TEXT NOT NULL,video_id TEXT NOT NULL,title TEXT NOT NULL,
                    slug TEXT NOT NULL,author TEXT NOT NULL,search_text TEXT NOT NULL,thumbnail_url TEXT,
                    preview_url TEXT,duration_label TEXT,published_label TEXT,views TEXT,rating INTEGER,
                    rating_votes INTEGER,added_at INTEGER NOT NULL,PRIMARY KEY(profile,shelf,video_id))
            """)
            for (shelf in listOf("BROWSE", "LATER", "FAVORITES")) {
                db.execSQL("""
                    INSERT INTO local_shelf_videos(profile,shelf,video_id,title,slug,author,search_text,views,added_at)
                    VALUES ('local',?,'42','Example','example','','example','1.2K',77)
                """, arrayOf(shelf))
            }
            db.version = 15
        }
        val folder = store.withDb { db ->
            assertEquals(16, db.version)
            assertEquals(0, db.rows("SELECT count(*) FROM local_shelf_videos WHERE shelf='FAVORITES'") { it.getInt(0) }.single())
            db.rows("SELECT id FROM local_libraries WHERE is_default=1") { it.getLong(0) }.single()
        }
        assertNotEquals(7L, folder)
        assertEquals(setOf(7L, folder), store.libraryIds(video))
        assertEquals(video.copy(views = "1200"), store.videos(folder).single())
        assertTrue(store.containsLocal(LocalShelf.BROWSE, video))
        assertTrue(store.containsLocal(LocalShelf.LATER, video))
        assertFalse(store.localVideos(LocalShelf.BROWSE).single().completed)
        assertTrue(runCatching { store.deleteLibrary(folder) }.isFailure)
        assertTrue(runCatching { store.renameLibrary(folder, "Not pinned") }.isFailure)
        val archive = store.exportLibraries()
        assertEquals(2, store.importLibraries(archive))
        store.clearFolder(folder)
        assertTrue(store.videos(folder).isEmpty())
        assertEquals(3, store.libraryIds(video).size)
        store.close()
        assertEquals(folder, store.withDb { db -> db.rows("SELECT id FROM local_libraries WHERE is_default=1") { it.getLong(0) }.single() })
    }

    @Test fun folderDeltaBatchCopyAndMoveAreIsolatedAtomicAndNotifyOnce() = isolated { store ->
        val a = store.createLibrary("A")
        val b = store.createLibrary("B")
        val c = store.createLibrary("C")
        store.addToFolders(setOf(a, c), listOf(video, other))
        store.updateMembership(video, add = setOf(b), remove = setOf(a))
        assertEquals(setOf(b, c), store.libraryIds(video))
        val revision = store.libraryRevision.value
        assertTrue(runCatching { store.updateMembership(video, setOf(99999L), setOf(b)) }.isFailure)
        assertTrue(runCatching { store.transferToFolder(c, 99999L, listOf(video, other), true) }.isFailure)
        assertEquals(setOf(b, c), store.libraryIds(video))
        assertEquals(revision, store.libraryRevision.value)
        store.transferToFolder(c, b, listOf(video, other), move = true)
        assertEquals(revision + 1, store.libraryRevision.value)
        assertTrue(store.videos(c).isEmpty())
        assertEquals(setOf(a, b), store.libraryIds(other))
        store.transferToFolder(b, c, listOf(other), move = false)
        store.removeFromFolder(b, listOf(video, other))
        assertTrue(store.libraryIds(video).isEmpty())
        assertEquals(setOf(a, c), store.libraryIds(other))
        assertFalse(store.containsLocal(LocalShelf.LATER, other))
    }

    @Test fun historyMergesBeforeFilteringAndCompletionCleanupNeverRemovesFavorites() = isolated { store ->
        val history = LocalShelf.BROWSE
        val later = LocalShelf.LATER
        val extra = video.copy(id = "43", title = "Only visit")
        store.recordVisit(video) { true }
        store.recordVisit(extra) { true }
        store.setLocal(later, video, true)
        store.setLocal(later, other, true)
        val folder = store.createLibrary("Keep")
        store.addToLibrary(folder, other)
        store.record(video, 6000, 10000)
        store.record(other, 45000, 60000)
        assertEquals(3, store.localVideos(history).size)
        assertEquals(1, store.localVideos(history, limit = 1, offset = 2).size)
        assertEquals("43", store.localVideos(history, filter = WatchFilter.BROWSED).single().video.id)
        assertEquals(6000L, store.localVideos(history, filter = WatchFilter.IN_PROGRESS).single().positionMs)
        assertEquals(6000L, store.position(video))
        assertEquals(other, store.localVideos(history, "second", Site.HANIME, filter = WatchFilter.COMPLETED).single().video)
        assertEquals(video, store.localVideos(later, filter = WatchFilter.UNFINISHED).single().video)
        store.clearCompletedLater()
        assertEquals(video, store.localVideos(later).single().video)
        assertEquals(setOf(folder), store.libraryIds(other))
        assertTrue(store.localVideos(history, filter = WatchFilter.COMPLETED).single().completed)
        assertTrue(runCatching { store.markCompleted(listOf(extra), true) { false } }.isFailure)
        assertEquals(1, store.localVideos(history, filter = WatchFilter.COMPLETED).size)
        store.markCompleted(listOf(video, extra), true)
        assertEquals(3, store.localVideos(history, filter = WatchFilter.COMPLETED).size)
        assertEquals(0L, store.position(video))
        store.markCompleted(listOf(extra), false)
        assertFalse(store.localVideos(history, filter = WatchFilter.BROWSED).single().played)
        store.removeLocal(history, listOf(other))
        assertEquals(2, store.localVideos(history).size)
        store.clearHistory()
        assertTrue(store.localVideos(history, filter = WatchFilter.COMPLETED).isEmpty())
        assertFalse(store.localVideos(later).single().completed)
        assertEquals(2, store.localVideos(history).size)
    }

    @Test fun localMembershipSurvivesReopenAndNeverAppearsInFolderArchives() = isolated { store ->
        val later = LocalShelf.LATER
        val category = store.createLibrary("FAVORITES")
        store.addToLibrary(category, video)
        val archive = store.exportLibraries()
        store.setLocal(later, other, true)
        store.setLocal(later, other, true)
        store.setLocal(later, video, false)
        assertEquals(1L, store.localRevision.value)
        store.recordVisit(video) { true }
        store.close()
        assertTrue(store.containsLocal(later, other))
        assertFalse(store.containsLocal(later, video))
        assertEquals(archive, store.exportLibraries())
        assertEquals(1, store.importLibraries(archive))
        store.setLocal(later, other, false)
        assertFalse(store.containsLocal(later, other))
        assertEquals(video, store.videos(category).single())
        assertEquals(video, store.localVideos(LocalShelf.BROWSE).single().video)
    }

    @Test fun visitsAndSearchCheckPermissionBeforeWritingAndStaySeparateFromResume() = isolated { store ->
        val history = LocalShelf.BROWSE
        store.recordVisit(video) { false }
        store.recordSearch("private", "local:r34") { false }
        assertEquals(0L, store.localRevision.value)
        assertTrue(store.localVideos(history).isEmpty())
        assertTrue(store.searchHistory("local:r34").isEmpty())
        store.recordVisit(video) { true }
        store.recordVisit(other) { true }
        val before = nowSeconds()
        store.recordVisit(video.copy(title = "42", url = "${Site.R34.base}/video/42/video/")) { true }
        val visits = store.localVideos(history)
        assertEquals(listOf(video, other), visits.map { it.video })
        assertTrue(visits.first().updatedAt in before..nowSeconds())
        assertTrue(store.history().isEmpty())
        store.record(video, 7000, 60000)
        store.record(other, 59000, 60000)
        assertEquals(2, store.localVideos(history).size)
        store.clearVisits()
        assertEquals(7000L, store.position(video))
        assertTrue(store.localVideos(history, filter = WatchFilter.BROWSED).isEmpty())
        assertEquals(2, store.localVideos(history).size)
        store.clearLocal(history)
        assertEquals(0L, store.position(video))
        assertTrue(store.localVideos(history).isEmpty())
        store.clearLocal(history)
        assertEquals(7L, store.localRevision.value)
    }

    @Test fun localFiltersPageAfterUnicodeAndSiteMatching() = isolated { store ->
        val shelf = LocalShelf.LATER
        val original = video.copy(title = "Été 100%_", author = "作者", views = "1.4K", rating = 90)
        val second = other.copy(title = "été 100")
        store.setLocal(shelf, original, true)
        store.setLocal(shelf, second, true)
        assertEquals(original, store.localVideos(shelf, " ÉTÉ ", limit = 1, offset = 1).single().video)
        assertEquals(original, store.localVideos(shelf, "%_").single().video)
        assertEquals(original, store.localVideos(shelf, "作者").single().video)
        assertEquals(second, store.localVideos(shelf, "42", Site.HANIME).single().video)
        assertEquals(original, store.localVideos(shelf, site = Site.R34).single().video)
        assertTrue(store.localVideos(shelf, "作者", Site.HANIME).isEmpty())
        assertTrue(runCatching { store.localVideos(shelf, limit = 0) }.isFailure)
        assertTrue(runCatching { store.localVideos(shelf, offset = -1) }.isFailure)
    }

    @Test fun bulkRemovalSpansBindWindowsAtomicallyAndNotifiesOnlyOnCommit() = isolated { store ->
        val shelf = LocalShelf.LATER
        store.setLocal(shelf, video, true)
        store.setLocal(shelf, other, true)
        val selection = List(1000) { video } + other
        store.withDb { db ->
            db.execSQL("""
                CREATE TRIGGER reject_removal BEFORE DELETE ON local_shelf_videos
                WHEN old.video_id = 'hanime1:42' BEGIN SELECT RAISE(ABORT, 'test'); END
            """)
        }
        assertTrue(runCatching { store.removeLocal(shelf, selection) }.isFailure)
        assertEquals(2, store.localVideos(shelf).size)
        assertEquals(2L, store.localRevision.value)
        store.withDb { it.execSQL("DROP TRIGGER reject_removal") }
        store.removeLocal(shelf, selection)
        assertTrue(store.localVideos(shelf).isEmpty())
        assertEquals(3L, store.localRevision.value)
    }

    @Test fun sameIdAcrossSitesAndAccountHistoryRemainIndependent() = isolated { store ->
        store.record(video, 5000, 60000)
        store.record(other, 6000, 60000)
        assertEquals(5000L, store.position(video))
        assertEquals(6000L, store.position(other))
        assertEquals(setOf(video.url, other.url), store.history().map { it.video.url }.toSet())
        store.record(other, 45000, 60000)
        assertEquals(0L, store.position(other))
        assertEquals(video.id, store.history().single().video.id)
        store.record(video, 4999, 60000)
        assertEquals(0L, store.position(video))
        repeat(22) { store.recordSearch("item$it", "A") }
        store.recordSearch(" ITEM20 ", "A")
        store.recordSearch("other", "B")
        assertEquals(20, store.searchHistory("A").size)
        assertEquals(listOf("ITEM20", "item21"), store.searchHistory("A").take(2))
        store.deleteSearch("item20", "A")
        assertEquals(19, store.searchHistory("A").size)
        store.clearSearchHistory("A")
        assertEquals(listOf("other"), store.searchHistory("B"))
    }

    @Test fun bundledAssetsMatchCountsAndDismissalSurvivesReseeding() = isolated { store ->
        val json = context.assets.open("curated_libraries/v1.json").bufferedReader().use { it.readText() }
        val pack = JSONObject(json).getJSONArray("libraries")
        val counts = (0 until pack.length()).associate { index ->
            val entry = pack.getJSONObject(index)
            store.bundledFolderName(entry.getString("name")) to entry.getJSONArray("videos").length()
        }
        assertTrue(counts.isNotEmpty())
        assertEquals(counts.size, store.importLibraries(json, bundled = true))
        val all = store.libraries()
        assertTrue(all.first().isDefault)
        assertEquals(counts, all.filterNot { it.isDefault }.associate { it.name to it.count })
        val first = all.first { !it.isDefault }
        store.deleteLibrary(first.id)
        assertTrue(store.videos(first.id).isEmpty())
        assertEquals(0, store.importLibraries(json, bundled = true))
        assertEquals(counts.size - 1, store.libraries().count { !it.isDefault })
    }

    @Test fun originalSeedNamesMigrateOnlyOnceWithoutOverwritingUserOrImportedNames() = isolated { store ->
        val original = "Author A"
        val label = store.bundledFolderName(original)
        val first = store.createLibrary(original)
        val edited = store.createLibrary("Custom title")
        val duplicate = store.createLibrary(label)
        store.transaction { db ->
            for ((key, id) in listOf("a" to first, "b" to edited)) {
                db.execSQL("UPDATE local_libraries SET seed_key=? WHERE id=?", arrayOf<Any>(key, id))
                db.execSQL("INSERT INTO curated_library_seeds(seed_key,pack_version) VALUES (?,1)", arrayOf(key))
            }
        }
        val manifest = """{"version":1,"libraries":[{"key":"a","name":"Author A"},
            {"key":"b","name":"Author B"}]}"""
        assertEquals(0, store.importLibraries(manifest, bundled = true))
        suspend fun name(id: Long) = store.libraries().single { it.id == id }.name
        assertEquals("$label (2)", name(first))
        assertEquals(label, name(duplicate))
        assertEquals("Custom title", name(edited))
        store.renameLibrary(first, original)
        assertEquals(0, store.importLibraries(manifest, bundled = true))
        assertEquals(original, name(first))
    }

    @Test fun incrementalPacksMatchLiteralPrefixesAndNeverReplaceUserLibraries() = isolated { store ->
        fun pack(version: Int, vararg ids: Int): String {
            val videos = ids.joinToString { """{"id":"$it","slug":"example","title":"Title"}""" }
            return """{"version":$version,"libraries":[{"key":"sample","name":"a_%","videos":[$videos]}]}"""
        }
        val original = store.createLibrary("a_%")
        val unrelated = store.createLibrary("abc（内置新增 v2）")
        store.addToLibrary(unrelated, video)
        assertEquals(1, store.importLibraries(pack(1, 42), bundled = true))
        assertTrue(store.videos(original).isEmpty())
        val seed = store.libraryIds(video).single { it != unrelated }
        assertEquals(1, store.importLibraries(pack(2, 42, 43), bundled = true))
        assertEquals(listOf(video.id), store.videos(seed).map { it.id })
        assertEquals(1, store.libraryIds(video.copy(id = "43")).size)
        assertEquals(0, store.importLibraries(pack(3, 42, 43), bundled = true))
        store.deleteLibrary(seed)
        assertEquals(0, store.importLibraries(pack(4, 44), bundled = true))
    }

    @Test fun continueWatchingMatchesResumeForLegacyRowsAndDurationBoundaries() = isolated { store ->
        store.record(video, 4999, 60000)
        assertTrue(store.history().isEmpty())
        store.record(video, 5000, 20001)
        assertEquals(5000L, store.position(video))
        assertEquals(5000L, store.history().single().positionMs)
        // A ten-second clip remains resumable; a legacy row at its completion boundary does not.
        store.withDb { it.execSQL("UPDATE playback_positions SET duration_ms=10000") }
        assertEquals(5000L, store.position(video))
        store.withDb { it.execSQL("UPDATE playback_positions SET duration_ms=6666") }
        assertEquals(0L, store.position(video))
        assertTrue(store.history().isEmpty())
        store.withDb { it.execSQL("UPDATE playback_positions SET duration_ms=NULL") }
        assertEquals(5000L, store.position(video))
        assertEquals(video, store.history().single().video)
    }

    @Test fun offlineProgressPreservesMetadataAndOnlinePlaybackCanRefreshIt() = isolated { store ->
        val rich = video.copy(thumbnail = "https://example.org/new.jpg", duration = "1:00")
        val local = video.copy(url = "${Site.R34.base}/video/42/video/", title = "Old title",
            thumbnail = "https://example.org/old.jpg")
        store.record(local, 6000, 60000)
        assertEquals(local, store.history().single().video)
        store.record(rich, 7000, 60000)
        store.record(local, 12000, 61000)
        store.close()
        val saved = store.history().single()
        assertEquals(rich, saved.video)
        assertEquals(12000L, saved.positionMs)
        assertEquals(61000L, saved.durationMs)
        val updated = rich.copy(title = "New", url = "${Site.R34.base}/video/42/new/")
        store.record(updated.copy(thumbnail = "", duration = ""), 8000, 60000)
        assertEquals(updated, store.history().single().video)
        store.record(other.copy(duration = "2:00"), 9000, 120000)
        store.record(other.copy(title = other.id), 10000, 120000)
        assertEquals(other.copy(duration = "2:00"), store.history().first().video)
    }

    @Test fun historySeekSurvivesRemovedBoundaryAndNewerWritesWithTimestampTies() = isolated { store ->
        store.transaction { db ->
            for (i in 1..7) db.execSQL("""INSERT INTO playback_positions
                (video_id,title,slug,position_ms,updated_at) VALUES (?,'Title','slug',6000,?)""",
                arrayOf<Any>(i.toString(), if (i < 3) 9 else 10))
        }
        val first = store.history(3)
        assertEquals(listOf("7", "6", "5"), first.map { it.video.id })
        store.removeHistory(first.last().video)
        store.removeHistory(first.first().video)
        store.record(video, 6000, 60000)
        val second = store.history(3, after = first.last())
        assertEquals(listOf("4", "3", "2"), second.map { it.video.id })
        store.record(second.last().video, 11000, 60000)
        assertEquals("1", store.history(3, after = second.last()).single().video.id)
    }

    @Test fun bulkImportReservesSuffixesAcrossCaseAliasesAndExistingGaps() = isolated { store ->
        store.createLibrary("Foo")
        store.createLibrary("Foo (3)")
        val entries = (1..50).joinToString { n ->
            val name = if (n % 2 == 0) "FOO" else "foo"
            """{"key":"$n","name":"$name","videos":[]}"""
        }
        assertEquals(50, store.importLibraries("""{"version":1,"libraries":[$entries]}"""))
        val names = store.withDb { db -> db.rows("SELECT name FROM local_libraries WHERE is_default=0 ORDER BY id") { it.getString(0) } }
        assertEquals(listOf("Foo", "Foo (3)", "foo (2)", "FOO (4)"), names.take(4))
        assertEquals("FOO (52)", names.last())
    }

    @Test fun sqlWindowsAndCompactSearchMatchGlobalFiltersAcrossSites() = isolated { store ->
        val id = store.createLibrary("Filters")
        store.transaction { db ->
            for (i in 1..520) {
                val key = if (i % 2 == 0) "hanime1:${i / 2}" else ((i + 1) / 2).toString()
                db.execSQL("""INSERT INTO local_library_videos
                    (library_id,video_id,title,slug,thumbnail_url,duration_label,added_at,rating,rating_votes)
                    VALUES (?,?,?,'example','https://example.org/cover.jpg',?,10,?,?)""",
                    arrayOf<Any>(id, key, "Äpfel $i", if (i % 2 == 0) "4:30" else "6:00", i % 4, i % 7))
            }
            db.execSQL("UPDATE local_library_videos SET rating=NULL WHERE video_id='1'")
            db.execSQL("UPDATE local_library_videos SET rating_votes=3000000000 WHERE video_id='2'")
        }
        val source = LocalVideoSource(store, id)
        val rows = store.videos(id)
        for (filter in listOf(
            PlaylistFilter(minRating = 2), PlaylistFilter(order = PlaylistOrder.RATING),
            PlaylistFilter(order = PlaylistOrder.VOTES, minVotes = 2),
            PlaylistFilter(query = "äPFEL", order = PlaylistOrder.LONGEST),
            PlaylistFilter(query = "äPFEL", order = PlaylistOrder.RATING, minRating = 1, minVotes = 3),
        )) {
            val expected = filter.select(rows)
            assertEquals(expected.take(511), source.page(filter, 511, 0))
            assertEquals(expected.drop(511), source.page(filter, 48, 511))
        }
    }

    @Test fun localPagesBreakTiesAndApplyFiltersToTheEntireLibrary() = isolated { store ->
        val id = store.createLibrary("Pages")
        store.transaction { db ->
            for (i in 1..55) {
                val title = if (i <= 3) "Äpfel $i" else "Other $i"
                db.execSQL("""INSERT INTO local_library_videos(library_id,video_id,title,slug,added_at,rating)
                    VALUES (?,?,?,'example',10,?)""", arrayOf<Any>(id, i.toString(), title, 100 - i))
                db.execSQL("""INSERT INTO playback_positions(video_id,title,slug,position_ms,updated_at)
                    VALUES (?,?,'example',6000,10)""", arrayOf(i.toString(), title))
            }
        }
        val expected = (55 downTo 1).map { it.toString() }
        val history = store.history(48) + store.history(48, 48)
        assertEquals(expected, history.map { it.video.id })
        assertTrue(store.history(48, 55).isEmpty())
        val source = LocalVideoSource(store, id)
        val first = source.page(PlaylistFilter(), 48, 0)
        assertEquals(48, first.size)
        assertEquals(expected, (first + source.page(PlaylistFilter(), 48, 48)).map { it.id })
        val filter = PlaylistFilter(query = "äPFEL", order = PlaylistOrder.RATING)
        assertEquals(listOf("1", "2"), source.page(filter, 2, 0).map { it.id })
        assertEquals("3", source.page(filter, 2, 2).single().id)
        assertEquals("1", source.page(filter.copy(query = ""), 1, 0).single().id)
    }

    @Test fun mergedLegacyBackupsStreamThroughDocumentPickerAndRestoreInOrder() = isolated { store ->
        val backup = File.createTempFile("library-test-", ".json", context.cacheDir)
        val uri = android.net.Uri.fromFile(backup)
        val resolver = context.contentResolver
        try {
            val title = "x".repeat(256 * 1024)
            for (name in listOf("一", "二")) {
                backup.bufferedWriter().use { out ->
                    out.write("""{"version":1,"libraries":[{"key":"a","name":"$name","videos":[""")
                    for (i in 1..20) {
                        if (i > 1) out.write(",")
                        out.write("""{"id":"$i","slug":"s","title":"$title","addedAt":10,"views":3000000000}""")
                    }
                    out.write("]}]}")
                }
                assertEquals(1, store.readBackup(resolver, uri))
            }
            store.createLibrary("Empty")
            store.writeBackup(resolver, uri, context.cacheDir)
            assertTrue(backup.length() > LIBRARY_ARCHIVE_CHARS.toLong())
            val revision = store.libraryRevision.value
            assertEquals(3, store.readBackup(resolver, uri))
            assertEquals(revision + 1, store.libraryRevision.value)
            store.withDb { db ->
                val copies = db.rows("SELECT id,name FROM local_libraries WHERE is_default=0 ORDER BY id") {
                    it.getLong(0) to it.getString(1)
                }.drop(3)
                assertEquals(listOf("一 (2)", "二 (2)", "Empty (2)"), copies.map { it.second })
                for ((id, name) in copies) {
                    val rows = db.rows("""SELECT video_id,length(title),views,added_at FROM local_library_videos
                        WHERE library_id=? ORDER BY added_at DESC,rowid DESC""", id.toString()) {
                        assertEquals(title.length, it.getInt(1))
                        assertEquals(3000000000L, it.getLong(2))
                        assertEquals(10L, it.getLong(3))
                        it.getString(0)
                    }
                    if (name == "Empty (2)") assertTrue(rows.isEmpty())
                    else assertEquals((1..20).map { it.toString() }, rows)
                }
            }
        } finally { backup.delete() }
    }

    @Test fun documentBackupPreservesSmallFormatAndRollsBackTruncatedStream() = isolated { store ->
        val backup = File.createTempFile("library-test-", ".json", context.cacheDir)
        val uri = android.net.Uri.fromFile(backup)
        try {
            val id = store.createLibrary("Small")
            store.addToLibrary(id, video)
            store.writeBackup(context.contentResolver, uri, context.cacheDir)
            assertEquals(store.exportLibraries(), backup.readText())
            val revision = store.libraryRevision.value
            backup.writeText("""{"version":2,"records":[{"name":"Copy"},{"id":"42","slug":"s","title":"T"}]""")
            assertTrue(runCatching { store.readBackup(context.contentResolver, uri) }.isFailure)
            assertEquals(revision, store.libraryRevision.value)
            assertEquals(setOf(id), store.libraryIds(video))
            assertEquals(listOf("Small"), store.withDb { db ->
                db.rows("SELECT name FROM local_libraries WHERE is_default=0") { it.getString(0) }
            })
            store.addToLibrary(id, video.copy(preview = "invalid"))
            backup.writeText("previous")
            assertTrue(runCatching { store.writeBackup(context.contentResolver, uri, context.cacheDir) }.isFailure)
            assertEquals("previous", backup.readText())
        } finally { backup.delete() }
    }

    @Test fun legacyStringArchiveKeepsItsCharacterLimit() = isolated { store ->
        val id = store.createLibrary("备份 \"一\"")
        store.addToLibrary(id, video)
        val backup = store.exportLibraries()
        val exact = backup.padEnd(LIBRARY_ARCHIVE_CHARS)
        assertEquals(1, store.importLibraries(exact.reader().use { it.readLibraryArchive() }))
        val over = exact + " "
        assertTrue(runCatching { over.reader().use { it.readLibraryArchive() } }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { store.importLibraries(over) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(2, store.libraryIds(video).size)
        // Each row fits in a CursorWindow but the full backup exceeds the limit.
        store.transaction { db ->
            repeat(16) { i ->
                db.execSQL("""INSERT INTO local_library_videos(library_id,video_id,title,slug)
                    VALUES (?,?,hex(zeroblob(262144)),'large')""", arrayOf<Any>(id, i.toString()))
            }
        }
        assertTrue(runCatching { store.exportLibraries() }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(2, store.libraryIds(video).size)
    }

    @Test fun exportRejectsLegacyRowsThatCannotBeImported() = isolated { store ->
        val id = store.createLibrary("Legacy")
        store.addToLibrary(id, video.copy(preview = "invalid"))
        assertTrue(runCatching { store.exportLibraries() }.exceptionOrNull() is IllegalArgumentException)
        store.addToLibrary(id, video.copy(preview = "https://example.org/preview"))
        assertEquals(1, store.importLibraries(store.exportLibraries()))
    }

    @Test fun relativePublicationDatesKeepTheirOriginalAnchorAcrossUpdatesAndBackup() = isolated { store ->
        val id = store.createLibrary("Publication dates")
        store.withDb { db ->
            db.execSQL("""INSERT INTO local_library_videos(library_id,video_id,title,slug,published_label,added_at)
                VALUES (?,'42','Example','example','1 day ago',1600000000),
                       (?,'43','Second','second','2 天前',1602592000),
                       (?,'44','Middle','middle','2020-09-24',1602592000)""", arrayOf(id, id, id))
        }
        suspend fun verify(library: Long) {
            val source = LocalVideoSource(store, library)
            val newest = PlaylistFilter(order = PlaylistOrder.NEWEST)
            assertEquals(listOf("43", "44", "42"), source.page(newest, 3, 0).map { it.id })
            assertEquals(listOf("42", "44", "43"),
                source.page(newest.copy(order = PlaylistOrder.OLDEST), 3, 0).map { it.id })
        }
        verify(id)
        store.addToLibrary(id, video) // Sparse update changes added_at but has no new publication date.
        verify(id)
        assertEquals(1, store.importLibraries(store.exportLibraries()))
        verify(store.libraryIds(video).single { it != id })
    }

    @Test fun missingObservationInOldArchivesDoesNotUseTheImportDate() = isolated { store ->
        val json = """{"version":1,"libraries":[{"key":"old","name":"Old","videos":[
            {"id":"42","slug":"example","title":"Example","publishedLabel":"yesterday"},
            {"id":"43","slug":"other","title":"Other","publishedLabel":"2020-01-02"}]}]}"""
        assertEquals(1, store.importLibraries(json))
        val library = store.libraryIds(video).single()
        val rows = store.videos(library).associateBy { it.id }
        assertTrue(rows.getValue("42").publishedLabel.isBlank())
        assertEquals("2020-01-02", rows.getValue("43").publishedLabel)
        store.addToLibrary(library, video.copy(publishedLabel = "2 days ago"))
        val saved = store.videos(library).single { it.id == "42" }.publishedLabel
        assertTrue(saved.endsWith("Z"))
        store.addToLibrary(library, video)
        assertEquals(saved, store.videos(library).single { it.id == "42" }.publishedLabel)
    }

    @Test fun abbreviatedViewsSurviveSparseUpdatesPagingAndArchiveRoundTrip() = isolated { store ->
        val id = store.createLibrary("View counts")
        store.addToLibrary(id, video.copy(views = "1.2K"))
        store.addToLibrary(id, other.copy(views = "2.5萬"))
        store.addToLibrary(id, video)
        store.addToLibrary(id, other.copy(views = "unknown"))
        store.close()
        val expected = listOf(other.copy(views = "25000"), video.copy(views = "1200"))
        val filter = PlaylistFilter(order = PlaylistOrder.VIEWS)
        assertEquals(expected, LocalVideoSource(store, id).page(filter, 2, 0))
        assertEquals(1, store.importLibraries(store.exportLibraries()))
        val copy = store.libraryIds(video).single { it != id }
        assertEquals(expected, LocalVideoSource(store, copy).page(filter, 2, 0))
        store.addToLibrary(copy, other.copy(views = "0"))
        assertEquals("0", store.videos(copy).single { it.site == Site.HANIME }.views)
    }

    @Test fun removingVideoTouchesOnlyChangedLibraryAndRollsBackIfTouchFails() = isolated { store ->
        store.seedIfNeeded()
        val older = store.createLibrary("Older")
        val newer = store.createLibrary("Newer")
        store.addToLibrary(older, video)
        store.withDb { db ->
            db.execSQL("UPDATE local_libraries SET updated_at=1 WHERE id=?", arrayOf(older))
            db.execSQL("UPDATE local_libraries SET updated_at=2 WHERE id=?", arrayOf(newer))
        }
        suspend fun order() = store.libraries().map { it.id }.filter { it == older || it == newer }
        val revision = store.libraryRevision.value
        store.removeFromLibrary(older, other)
        assertEquals(revision, store.libraryRevision.value)
        assertEquals(listOf(newer, older), order())
        store.withDb { db ->
            db.execSQL("CREATE TRIGGER reject_touch BEFORE UPDATE OF updated_at ON local_libraries " +
                "BEGIN SELECT RAISE(ABORT, 'test'); END")
        }
        assertTrue(runCatching { store.removeFromLibrary(older, video) }.isFailure)
        assertTrue(older in store.libraryIds(video))
        assertEquals(revision, store.libraryRevision.value)
        store.withDb { it.execSQL("DROP TRIGGER reject_touch") }
        store.removeFromLibrary(older, video)
        assertEquals(revision + 1, store.libraryRevision.value)
        assertFalse(older in store.libraryIds(video))
        assertEquals(listOf(older, newer), order())
    }

    @Test fun libraryRoundTripAndMalformedArchiveRollback() = isolated { store ->
        val id = store.createLibrary("  Test  ")
        store.addToLibrary(id, video)
        store.addToLibrary(id, other)
        store.addToLibrary(id, video)
        assertEquals(2, store.videos(id).size)
        val backup = store.exportLibraries()
        assertEquals(1, store.importLibraries(backup))
        val copy = store.libraryIds(video).single { it != id }
        assertEquals(store.videos(id), store.videos(copy))
        store.removeFromLibrary(id, video)
        assertEquals(setOf(copy), store.libraryIds(video))
        val broken = JSONObject(backup)
        broken.getJSONArray("libraries").put(JSONObject())
        val before = store.libraryIds(video)
        assertTrue(runCatching { store.importLibraries(broken.toString()) }.isFailure)
        assertEquals(before, store.libraryIds(video))
    }
}
