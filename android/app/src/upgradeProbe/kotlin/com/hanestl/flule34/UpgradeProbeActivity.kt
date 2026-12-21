package com.hanestl.flule34

import android.app.Activity
import com.hanestl.flule34.storage.DriftSchema
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.widget.TextView
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

// Only included by the opt-in debug probe. No network access or real account data.
class UpgradeProbeActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName == "com.hanestl.flule34.upgradecheck")
        val status = TextView(this).apply {
            text = "Checking local upgrade..."
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(android.graphics.Color.WHITE)
            setTextColor(android.graphics.Color.BLACK)
            setPadding(48, 48, 48, 48)
        }
        setContentView(status)
        scope.launch {
            status.text = try {
                withContext(Dispatchers.IO) {
                    if (BuildConfig.SEED_UPGRADE) seed() else verify()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { "FAIL: ${e.javaClass.simpleName}" }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun seed(): String {
        val file = File(getDir("flutter", MODE_PRIVATE), "flule34.sqlite")
        val settings = preferencesDataStoreFile("FlutterSharedPreferences")
        check(!file.exists() && !settings.exists())
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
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
        val job = SupervisorJob()
        try {
            val old = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { settings }
            old.edit {
                it[stringPreferencesKey("flule34.settings.language")] = "japanese"
                it[stringPreferencesKey("flule34.settings.download_quality")] = "p720"
            }
        } finally { job.cancelAndJoin() }
        return "SEEDED: 2052 / SQLite v1 / DataStore"
    }

    private suspend fun verify(): String {
        val app = application as HaruApp
        withTimeout(10000) { app.ready.first { it } }
        check(app.prefs.getString("language", null) == "ja")
        check(app.prefs.getString("downloadQuality", null) == "720p")
        check(preferencesDataStoreFile("FlutterSharedPreferences").isFile)
        check(app.store.position(Video(Site.R34, "42", "Test", "")) == 9000L)
        check(app.store.position(Video(Site.R34, "43", "Test", "")) == 15000L)
        app.store.withDb { db ->
            check(db.version == DriftSchema.VERSION)
            db.rawQuery("SELECT count(*) FROM local_libraries WHERE is_default=1", null).use {
                check(it.moveToFirst() && it.getLong(0) == 1L)
            }
            db.rawQuery("SELECT count(*) FROM local_shelf_videos", null).use {
                check(it.moveToFirst() && it.getLong(0) == 0L)
            }
            db.rawQuery("SELECT state FROM download_records WHERE id = 'task'", null).use {
                check(it.moveToFirst() && it.getString(0) == "complete")
            }
            db.rawQuery("PRAGMA foreign_key_check", null).use { check(!it.moveToFirst()) }
        }
        return "PASS: ${BuildConfig.VERSION_CODE} / SQLite v${DriftSchema.VERSION} / history / download / settings"
    }
}
