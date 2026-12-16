package com.hanestl.flule34.downloads

import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
class DownloadRecoveryTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp

    private fun sample(
        pending: Boolean, contents: ByteArray = byteArrayOf(1, 2), active: Boolean = pending,
        test: suspend (Download) -> Unit,
    ) = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val id = UUID.randomUUID().toString()
        val name = "haru-$id.mp4"
        val resolver = app.contentResolver
        val target = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(target)).use { it.write(contents) }
            if (!pending) resolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            app.store.transaction { db ->
                db.execSQL("INSERT OR IGNORE INTO user_accounts(user_id) VALUES(?)", arrayOf(OWNER))
                db.execSQL("""
                    INSERT INTO download_records (id, user_id, video_id, title, quality, state, task_id,
                        file_path, file_name, bytes_downloaded, total_bytes)
                    VALUES (?, ?, ?, 'Test', '720p', ?, ?, ?, ?, 4, 4)
                """, arrayOf(id, OWNER, id, if (active) "running" else "complete", "native:$id", target.toString(), name))
            }
            val row = checkNotNull(app.findDownload(id))
            try {
                app.partial(row).writeBytes(byteArrayOf(1, 2, 3, 4))
                test(row)
            } finally {
                app.clearPartial(row)
            }
        } finally {
            resolver.delete(target, null, null)
            app.store.withDb { it.delete("download_records", "id=?", arrayOf(id)) }
        }
        Unit
    }

    @Test fun interruptedCopyReusesPendingDestination() = sample(true) { row ->
        assertTrue(app.recoverPublished(row))
        val done = checkNotNull(app.findDownload(row.id))
        assertTrue(done.complete)
        assertEquals(row.path, done.path)
        assertFalse(app.partial(row).exists())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4),
            app.contentResolver.openInputStream(android.net.Uri.parse(row.path))!!.use { it.readBytes() })
    }

    @Test fun missingSourceDropsOnlyTheOwnedPendingTarget() = sample(true) { row ->
        app.clearPartial(row)
        assertFalse(app.recoverPublished(row))
        assertTrue(checkNotNull(app.findDownload(row.id)).path.isBlank())
        assertFalse(app.removeFile(row.path))
    }

    @Test fun replacedVisibleCopyKeepsBothFilesAndDoesNotComplete() =
        sample(false, byteArrayOf(1, 2, 3, 9), active = true) { row ->
            assertTrue(app.validFile(row))
            assertFalse(app.recoverPublished(row))
            assertTrue(checkNotNull(app.findDownload(row.id)).active)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), app.partial(row).readBytes())
            assertArrayEquals(byteArrayOf(1, 2, 3, 9),
                app.contentResolver.openInputStream(android.net.Uri.parse(row.path))!!.use { it.readBytes() })
        }

    @Test fun visibleCopyWithoutSourceCannotBeVerifiedOrRemoved() =
        sample(false, byteArrayOf(1, 2, 3, 4), active = true) { row ->
            app.clearPartial(row)
            assertFalse(app.recoverPublished(row))
            assertTrue(checkNotNull(app.findDownload(row.id)).active)
            assertTrue(app.validFile(row))
        }

    @Test fun matchingVisibleCopyCompletesWithoutRecopying() =
        sample(false, byteArrayOf(1, 2, 3, 4), active = true) { row ->
            assertTrue(app.recoverPublished(row))
            val done = checkNotNull(app.findDownload(row.id))
            assertTrue(done.complete)
            assertEquals(row.path, done.path)
            assertFalse(app.partial(row).exists())
        }

    @Test fun visiblePartialIsNeverOverwritten() = sample(false) { row ->
        assertFalse(app.recoverPublished(row.copy(state = "running")))
        assertArrayEquals(byteArrayOf(1, 2),
            app.contentResolver.openInputStream(android.net.Uri.parse(row.path))!!.use { it.readBytes() })
    }

    @Test fun deletedMediaCanBeDownloadedAgainAfterConfirmation() = sample(false) { row ->
        assertTrue(app.removeFile(row.path))
        val status = app.fileStatus(row)
        assertEquals(DownloadFileStatus.UNAVAILABLE, status)
        assertFalse(row.canRetry(status))
        assertTrue(row.canRetry(status, confirmUnavailable = true))
        assertFalse(row.canRetry(DownloadFileStatus.VALID, confirmUnavailable = true))
    }
}
