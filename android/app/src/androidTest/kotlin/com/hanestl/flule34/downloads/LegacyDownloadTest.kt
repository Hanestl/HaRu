package com.hanestl.flule34.downloads

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LegacyDownloadTest {
    @Test fun startupRestoresOnlyActiveDownloadsInListOrder() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        val prefix = UUID.randomUUID().toString()
        val states = listOf("queued", "paused", "running", "complete", "failed", "canceled", "waiting_to_retry")
        app.store.transaction { db ->
            db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id) VALUES(?)", arrayOf(OWNER))
            states.forEachIndexed { index, state ->
                val id = "$prefix-$index"
                db.execSQL("""
                    INSERT INTO download_records (id, user_id, video_id, title, quality, state, task_id, created_at, file_name, bytes_downloaded)
                    VALUES (?, ?, ?, 'Test', '720p', ?, ?, ?, 'test.mp4', 0)
                """, arrayOf<Any>(id, OWNER, id, state, if (index == 2) "native:$id" else "legacy:$id", index.toLong()))
            }
            val all = db.readDownloads(activeOnly = false).filter { it.id.startsWith(prefix) }
            val pending = db.readDownloads(activeOnly = true).filter { it.id.startsWith(prefix) }
            assertEquals(states.reversed(), all.map { it.state })
            assertEquals(listOf("waiting_to_retry", "running", "queued"), pending.map { it.state })
            assertEquals(all.filter { it.active }, pending)
            db.delete("download_records", "user_id=? AND id LIKE ?", arrayOf(OWNER, "$prefix-%"))
        }
        Unit
    }

    @Test fun externalPlayerOnlyGetsReadAccessToOneDownload() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        val media = "content://media/external/downloads/123"
        val intent = requireNotNull(app.externalVideoIntent(media))
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals(media, intent.dataString)
        assertEquals("video/mp4", intent.type)
        assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        val dir = android.os.Environment.getExternalStorageDirectory()
        val file = File(dir, "Download/Flule34/clip #1 %.mp4")
        val local = requireNotNull(app.externalVideoIntent(file.absolutePath))
        assertEquals("content", local.data?.scheme)
        assertEquals("${app.packageName}.downloads", local.data?.authority)
        assertEquals(file.name, local.data?.lastPathSegment)
        assertEquals(local.data, app.externalVideoIntent(android.net.Uri.fromFile(file).toString())?.data)
        assertNull(app.externalVideoIntent(File(dir, "Download/Flule34/../private.mp4").absolutePath))
        assertNull(app.externalVideoIntent(File(app.filesDir, "private.mp4").absolutePath))
        assertNull(app.externalVideoIntent("https://example.invalid/video.mp4"))
        assertNull(app.externalVideoIntent("content://example.invalid/unknown"))
    }

    @Test fun externalPlayerRejectsCollectionsAndAcceptsLegacyMediaItems() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        for (path in listOf("external/downloads", "external_primary/file", "1234-abcd/video/media")) {
            val collection = "content://media/$path"
            val item = "$collection/42"
            assertEquals(item, app.externalVideoIntent(item)?.dataString)
            for (uri in listOf(collection, "$collection/", "$collection/-1", "$collection/abc",
                "$collection/4%2F2", "$item/children", "$item?limit=1", "$item#other")) {
                assertNull(uri, app.externalVideoIntent(uri))
            }
        }
        assertNull(app.externalVideoIntent("content://media/external/images/media/42"))
        assertNull(app.externalVideoIntent("content://com.android.externalstorage.documents/tree/primary%3ADownload"))
        val directory = File(app.cacheDir, UUID.randomUUID().toString())
        assertTrue(directory.mkdir())
        try {
            assertFalse(app.removeFile(directory.absolutePath))
            assertTrue(directory.isDirectory)
        } finally {
            directory.delete()
        }
    }

    @Test fun invalidCleanupPreservesUnavailableFilesAndStaleSelections() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        val id = UUID.randomUUID().toString()
        val unavailable = File(app.cacheDir, "$id-offline/clip.mp4")
        val missing = File(app.cacheDir, "$id-missing.mp4")
        try {
            app.store.transaction { db ->
                db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id) VALUES(?)", arrayOf(OWNER))
                db.execSQL("""
                    INSERT INTO download_records (id, user_id, video_id, title, quality, state, task_id,
                        file_path, file_name, bytes_downloaded, total_bytes)
                    VALUES (?, ?, ?, 'Test', '720p', 'complete', 'legacy', ?, ?, 128, 128)
                """, arrayOf(id, OWNER, id, unavailable.absolutePath, unavailable.name))
            }
            val original = requireNotNull(app.findDownload(id))
            assertEquals(DownloadFileStatus.UNAVAILABLE, app.fileStatus(original))
            assertEquals(0, app.removeDownloads(listOf(original), DeleteMode.INVALID).deleted)
            assertFalse(app.restart(original))
            app.updateDownload(original) { putNull("file_path") }
            val noPath = requireNotNull(app.findDownload(id))
            assertTrue(noPath.path.isBlank())
            assertTrue(noPath.canRetry(app.fileStatus(noPath)))
            assertEquals(0, app.removeDownloads(listOf(noPath), DeleteMode.INVALID).deleted)
            assertEquals(0, app.removeDownloads(listOf(noPath), DeleteMode.FILES).deleted)
            assertEquals(noPath, app.findDownload(id))
            app.updateDownload(original) { put("file_path", missing.absolutePath); put("file_name", missing.name) }
            assertEquals(0, app.removeDownloads(listOf(original), DeleteMode.INVALID).deleted)
            val current = requireNotNull(app.findDownload(id))
            assertEquals(DownloadFileStatus.INVALID, app.fileStatus(current))
            assertEquals(1, app.removeDownloads(listOf(current), DeleteMode.INVALID).deleted)
            assertNull(app.findDownload(id))
        } finally {
            app.store.withDb { db -> db.delete("download_records", "id=? AND user_id=?", arrayOf(id, OWNER)) }
        }
        Unit
    }

    @Test fun deletionRefusesIncompleteChangedAndMismatchedFiles() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        val id = UUID.randomUUID().toString()
        val file = File.createTempFile("delete-check-", ".mp4", app.cacheDir)
        val data = ByteArray(128) { it.toByte() }
        try {
            file.writeBytes(data)
            app.store.transaction { db ->
                db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id) VALUES(?)", arrayOf(OWNER))
                db.execSQL("""
                    INSERT INTO download_records (id, user_id, video_id, title, quality, state, task_id,
                        file_path, file_name, bytes_downloaded, total_bytes)
                    VALUES (?, ?, ?, 'Test', '720p', 'complete', 'legacy', ?, ?, 128, 0)
                """, arrayOf(id, OWNER, id, file.absolutePath, file.name))
            }
            suspend fun current() = requireNotNull(app.findDownload(id))
            val incomplete = current()
            assertTrue(app.validFile(incomplete))
            assertEquals(0, app.removeDownloads(listOf(incomplete), DeleteMode.FILES).deleted)
            app.updateDownload(current()) { put("total_bytes", 128L) }
            assertEquals(0, app.removeDownloads(listOf(incomplete), DeleteMode.FILES).deleted)
            val selected = current()
            file.writeBytes(data.copyOf(64))
            assertEquals(0, app.removeDownloads(listOf(selected), DeleteMode.FILES).deleted)
            assertArrayEquals(data.copyOf(64), file.readBytes())
            file.writeBytes(data)
            assertEquals(1, app.removeDownloads(listOf(current()), DeleteMode.FILES).deleted)
            assertFalse(file.exists())
            assertNull(app.findDownload(id))
        } finally {
            file.delete()
            app.store.withDb { db -> db.delete("download_records", "id=? AND user_id=?", arrayOf(id, OWNER)) }
        }
        Unit
    }

    @Test fun reconcileWithoutChangingFilesOrOverwritingNewTasks() = runBlocking(Dispatchers.IO) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
        check(app.packageName.endsWith(".nativedebug"))
        val id = UUID.randomUUID().toString()
        val file = File.createTempFile("legacy-", ".mp4", app.cacheDir)
        val contents = ByteArray(128) { it.toByte() }
        try {
            file.writeBytes(contents)
            app.store.transaction { db ->
                db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id) VALUES(?)", arrayOf(OWNER))
                db.execSQL("""
                    INSERT INTO download_records (id, user_id, video_id, title, quality, state, task_id,
                        file_path, file_name, bytes_downloaded, total_bytes)
                    VALUES (?, ?, ?, 'Test', '720p', 'running', 'legacy', ?, ?, 64, 128)
                """, arrayOf(id, OWNER, id, file.absolutePath, file.name))
            }
            suspend fun current() = requireNotNull(app.findDownload(id))
            val initial = current()
            app.reconcileLegacyDownload(initial)
            assertTrue(current().complete)
            assertEquals(128L, current().bytes)
            assertArrayEquals(contents, file.readBytes())

            app.updateDownload(current()) { put("state", "running"); put("total_bytes", 256L) }
            app.reconcileLegacyDownload(current())
            assertEquals("paused", current().state)
            app.reconcileLegacyDownload(current())
            assertEquals("paused", current().state)
            assertArrayEquals(contents, file.readBytes())

            app.updateDownload(current()) { put("task_id", "native:$id"); put("state", "queued") }
            app.reconcileLegacyDownload(initial)
            assertEquals("queued", current().state)
            assertEquals("native:$id", current().task)
        } finally {
            file.delete()
            app.store.withDb { db -> db.delete("download_records", "id=? AND user_id=?", arrayOf(id, OWNER)) }
        }
        Unit
    }
}
