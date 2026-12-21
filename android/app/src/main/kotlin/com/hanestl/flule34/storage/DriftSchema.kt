package com.hanestl.flule34.storage

import android.database.sqlite.SQLiteDatabase
import com.hanestl.flule34.account.viewCount

// v16 keeps folder IDs and associates completion with the same lifetime as resume data.
internal object DriftSchema {
    const val VERSION = 16

    fun create(db: SQLiteDatabase) {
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
                video_id TEXT NOT NULL,
                title TEXT,
                slug TEXT,
                thumbnail_url TEXT,
                duration_label TEXT,
                position_ms INTEGER NOT NULL DEFAULT (0),
                duration_ms INTEGER,
                completed INTEGER NOT NULL DEFAULT 0 CHECK (completed IN (0, 1)),
                search_text TEXT,
                updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (video_id)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS download_records (
                id TEXT NOT NULL,
                user_id TEXT NOT NULL REFERENCES user_accounts(user_id) ON DELETE CASCADE,
                video_id TEXT NOT NULL,
                title TEXT NOT NULL,
                quality TEXT NOT NULL,
                thumbnail_url TEXT,
                file_name TEXT,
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
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS search_histories (
                user_id TEXT NOT NULL REFERENCES user_accounts(user_id) ON DELETE CASCADE,
                normalized_query TEXT NOT NULL,
                display_query TEXT NOT NULL,
                last_searched_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (user_id, normalized_query)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS local_libraries (
                id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                normalized_name TEXT NOT NULL,
                seed_key TEXT,
                is_default INTEGER NOT NULL DEFAULT 0 CHECK (is_default IN (0, 1)),
                created_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                UNIQUE (normalized_name)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS curated_library_seeds (
                seed_key TEXT NOT NULL,
                pack_version INTEGER NOT NULL,
                dismissed INTEGER NOT NULL DEFAULT (0) CHECK (dismissed IN (0, 1)),
                applied_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (seed_key)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS local_library_videos (
                library_id INTEGER NOT NULL REFERENCES local_libraries(id) ON DELETE CASCADE,
                video_id TEXT NOT NULL,
                title TEXT NOT NULL,
                slug TEXT NOT NULL,
                thumbnail_url TEXT,
                preview_url TEXT,
                duration_label TEXT,
                published_label TEXT,
                views INTEGER,
                rating INTEGER,
                rating_votes INTEGER,
                added_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (library_id, video_id)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS translation_overrides (
                site_id TEXT NOT NULL DEFAULT ('rule34video'),
                source_language TEXT NOT NULL DEFAULT ('en'),
                target_language TEXT NOT NULL DEFAULT ('zh-Hans'),
                kind TEXT NOT NULL,
                canonical_name TEXT NOT NULL,
                source_text TEXT,
                video_slug TEXT,
                translation TEXT NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (site_id, kind, canonical_name, target_language)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS learned_translations (
                site_id TEXT NOT NULL DEFAULT ('rule34video'),
                source_language TEXT NOT NULL DEFAULT ('en'),
                target_language TEXT NOT NULL DEFAULT ('zh-Hans'),
                kind TEXT NOT NULL,
                canonical_name TEXT NOT NULL,
                source_text TEXT NOT NULL,
                translation TEXT NOT NULL,
                provider_id TEXT,
                provider_name TEXT,
                video_slug TEXT,
                created_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (site_id, kind, canonical_name, target_language)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS built_in_translation_states (
                site_id TEXT NOT NULL DEFAULT ('rule34video'),
                source_language TEXT NOT NULL DEFAULT ('en'),
                target_language TEXT NOT NULL DEFAULT ('zh-Hans'),
                kind TEXT NOT NULL,
                canonical_name TEXT NOT NULL,
                introduced_pack_version INTEGER NOT NULL,
                protect_existing_learned INTEGER NOT NULL DEFAULT (0) CHECK (protect_existing_learned IN (0, 1)),
                updated_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (site_id, kind, canonical_name, target_language)
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS translation_catalog_packs (
                pack_key TEXT NOT NULL,
                pack_version INTEGER NOT NULL,
                applied_at INTEGER NOT NULL DEFAULT (CAST(strftime('%s', CURRENT_TIMESTAMP) AS INTEGER)),
                PRIMARY KEY (pack_key)
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_playback_positions_updated_at ON playback_positions(updated_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_download_records_task_id ON download_records(task_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_download_records_user_state ON download_records(user_id, state)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_search_histories_user_last_searched ON search_histories(user_id, last_searched_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_local_library_videos_video_id ON local_library_videos(video_id)")
        // This profile belongs to the device, not user_accounts. Neither sign-out nor a
        // category import should touch it. Do not infer visits from existing playback data.
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS local_shelf_videos (
                profile TEXT NOT NULL,
                shelf TEXT NOT NULL,
                video_id TEXT NOT NULL,
                title TEXT NOT NULL,
                slug TEXT NOT NULL,
                author TEXT NOT NULL,
                search_text TEXT NOT NULL,
                thumbnail_url TEXT,
                preview_url TEXT,
                duration_label TEXT,
                published_label TEXT,
                views TEXT,
                rating INTEGER,
                rating_votes INTEGER,
                added_at INTEGER NOT NULL,
                PRIMARY KEY (profile, shelf, video_id)
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_local_shelf_order ON local_shelf_videos(profile, shelf, added_at)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_default_folder ON local_libraries(is_default) WHERE is_default=1")
        // Identity must never depend on language or an existing folder with the same display name.
        db.execSQL("""
            INSERT INTO local_libraries(name,normalized_name,is_default)
            SELECT 'Default favorites',lower(hex(randomblob(16))),1
            WHERE NOT EXISTS (SELECT 1 FROM local_libraries WHERE is_default=1)
        """)
    }

    // SQLiteOpenHelper wraps all steps and user_version in one transaction.
    fun upgrade(db: SQLiteDatabase, from: Int) {
        require(from in 1 until VERSION)
        if (from < 8) db.execSQL("ALTER TABLE playback_positions RENAME TO playback_positions_legacy")
        if (from < 5) {
            db.execSQL("ALTER TABLE download_records ADD COLUMN thumbnail_url TEXT")
            db.execSQL("ALTER TABLE download_records ADD COLUMN file_name TEXT")
        }
        if (from in 4..5) db.execSQL("ALTER TABLE local_libraries ADD COLUMN seed_key TEXT")
        if (from in 4..6) db.execSQL("ALTER TABLE local_library_videos ADD COLUMN preview_url TEXT")
        // Some upgrades restore a subset of old tables. Missing ones will be created below.
        fun hasTable(name: String) = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
            arrayOf(name)).use { it.moveToFirst() }
        if (from >= 4 && hasTable("local_libraries")) {
            db.execSQL("ALTER TABLE local_libraries ADD COLUMN is_default INTEGER NOT NULL DEFAULT 0 CHECK (is_default IN (0, 1))")
        }
        if (from >= 8 && hasTable("playback_positions")) {
            // Old zero positions were ambiguous (never watched or ended); never guess completion.
            db.execSQL("ALTER TABLE playback_positions ADD COLUMN completed INTEGER NOT NULL DEFAULT 0 CHECK (completed IN (0, 1))")
            db.execSQL("ALTER TABLE playback_positions ADD COLUMN search_text TEXT")
        }

        val translations = buildList {
            if (from in 9..12) add("translation_overrides")
            if (from in 10..12) add("learned_translations")
            if (from in 11..12) add("built_in_translation_states")
        }
        for (table in translations) db.execSQL("ALTER TABLE $table RENAME TO ${table}_legacy")
        create(db)
        if (from == 15) {
            // A v15 standalone favorite is an explicit save, even if it also occurs in a preset.
            db.execSQL("""
                INSERT INTO local_library_videos(library_id,video_id,title,slug,thumbnail_url,preview_url,
                    duration_label,published_label,views,rating,rating_votes,added_at)
                SELECT (SELECT id FROM local_libraries WHERE is_default=1),video_id,title,slug,thumbnail_url,
                    preview_url,duration_label,published_label,views,rating,rating_votes,added_at
                FROM local_shelf_videos WHERE profile='local' AND shelf='FAVORITES' ORDER BY added_at,rowid
            """)
            // The old shelf accepted display labels like 1.2K; archives require an integer.
            db.rawQuery("SELECT * FROM local_shelf_videos WHERE profile='local' AND shelf='FAVORITES' AND views IS NOT NULL", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val video = cursor.video(true)
                    db.execSQL("UPDATE local_library_videos SET views=? WHERE video_id=? AND library_id=" +
                        "(SELECT id FROM local_libraries WHERE is_default=1)", arrayOf<Any?>(video.viewCount(), video.storageId))
                }
            }
            db.execSQL("DELETE FROM local_shelf_videos WHERE profile='local' AND shelf='FAVORITES'")
        }

        if (from < 8) {
            val fields = if (from == 1) "video_id, position_ms, duration_ms, updated_at" else
                "video_id, position_ms, duration_ms, updated_at, title, slug, thumbnail_url, duration_label"
            // Last write wins across accounts. rowid breaks ties in the same second.
            db.execSQL("""
                INSERT OR REPLACE INTO playback_positions ($fields)
                SELECT $fields FROM playback_positions_legacy ORDER BY updated_at, rowid
            """)
            db.execSQL("DROP TABLE playback_positions_legacy")
        }
        for (table in translations) {
            // v9 had neither source_text nor video_slug. Defaults fill the new language keys.
            val columns = db.rawQuery("PRAGMA table_info(${table}_legacy)", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }.joinToString { "\"${it.replace("\"", "\"\"")}\"" }
            db.execSQL("INSERT INTO $table ($columns) SELECT $columns FROM ${table}_legacy")
            db.execSQL("DROP TABLE ${table}_legacy")
        }
    }
}
