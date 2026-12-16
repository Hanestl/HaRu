package com.hanestl.flule34.downloads

import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// Exercise the pre-Q path using an isolated volume on every API level. No shared files or network.
@RunWith(AndroidJUnit4::class)
class LegacyPublicationTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
    private val data = ByteArray(150_000) { it.toByte() }

    private fun sample(test: suspend (Download, File, File) -> Unit) = runBlocking(Dispatchers.IO) {
        check(app.packageName.endsWith(".nativedebug"))
        app.ready.first { it }
        val id = UUID.randomUUID().toString()
        val video = Video(Site.R34, id, "Clip", "https://example.invalid/")
        val root = File(app.cacheDir, id)
        check(root.mkdir())
        val directory = File(root, "public").also { check(it.mkdir()) }
        val cache = File(root, "cache").also { check(it.mkdir()) }
        check(app.insertDownload(video, "720p", id, TASK_PREFIX + id))
        val row = checkNotNull(app.findDownload(id))
        try {
            app.partial(row).writeBytes(data)
            test(row, directory, cache)
        } finally {
            app.stageReceipt(row).delete()
            app.clearPartial(row)
            app.findDownload(id)?.let { app.deleteDownload(it) }
            root.deleteRecursively()
        }
        Unit
    }

    @Test fun externalCacheMovesCompleteMediaToAnIsolatedDownloadsDirectory() = sample { row, _, _ ->
        // API 29+ restricts raw access to public Downloads. Use the real external volume and
        // app-scoped Downloads for the cross-directory operation without granting broad access.
        val external = checkNotNull(app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS))
        val directory = File(external, row.id)
        check(directory.mkdir())
        try {
            val source = app.partial(row)
            try {
                app.publishLegacyFile(row, source, source.length(), DownloadMedia.MP4, directory)
            } catch (e: ErrnoException) {
                // Modern Android can mount external cache and files separately. Only pre-Q
                // uses this publisher in production, so it must pass with the default cache.
                if (Build.VERSION.SDK_INT < 29 || e.errno != OsConstants.EXDEV) throw e
                val interrupted = checkNotNull(app.findDownload(row.id))
                assertFalse(interrupted.complete)
                assertTrue(directory.list()!!.isEmpty())
                assertFalse(app.stageReceipt(row).exists())
                assertArrayEquals(data, source.readBytes())

                // Retry a real directory rename between siblings on the destination mount.
                val cache = File(external, "cache-${row.id}")
                check(cache.mkdir())
                try {
                    app.publishLegacyFile(interrupted, source, source.length(), DownloadMedia.MP4, directory, cache)
                    assertTrue(cache.list()!!.isEmpty())
                } finally {
                    cache.deleteRecursively()
                }
            }
            val saved = checkNotNull(app.findDownload(row.id))
            assertTrue(saved.complete && app.validFile(saved))
            val uri = Uri.parse(saved.path)
            assertEquals(directory, File(checkNotNull(uri.path)).parentFile?.parentFile)
            assertArrayEquals(data, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            assertFalse(app.stageReceipt(row).exists())
            assertFalse(source.exists())
            assertEquals(1, app.removeDownloads(listOf(saved), DeleteMode.FILES).deleted)
            assertFalse(File(checkNotNull(uri.path)).exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun restartCleansOnlyReceiptedSourcePrefixesAndKeepsUnknownSiblings() = sample { row, _, cache ->
        fun File.identity() = Os.lstat(absolutePath).let { "${it.st_dev}:${it.st_ino}" }
        val key = UUID.randomUUID().toString()
        val stage = File(cache, ".publish-$key").apply { check(mkdir()) }
        val file = File(stage, row.name).apply { writeBytes(data.copyOf(32)) }
        val sibling = File(stage, "unknown").apply { writeText("existing") }
        val receipt = app.stageReceipt(row)
        val proof = "$key\n${row.name}\n${stage.identity()}\n${file.identity()}"
        receipt.writeText(proof)
        file.writeText("different bytes")
        app.cleanLegacyStage(row, cache)
        assertEquals("different bytes", file.readText())
        file.writeBytes(data.copyOf(32))
        receipt.writeText(proof)
        app.cleanLegacyStage(row, cache)
        assertFalse(file.exists())
        assertEquals("existing", sibling.readText())
        assertFalse(receipt.exists())
    }

    @Test fun unavailableCacheDoesNotLoseOrReplaceCleanupReceipt() = sample { row, dir, cache ->
        fun File.identity() = Os.lstat(absolutePath).let { "${it.st_dev}:${it.st_ino}" }
        val key = UUID.randomUUID().toString()
        val stage = File(cache, ".publish-$key").apply { check(mkdir()) }
        val file = File(stage, row.name).apply { writeBytes(data.copyOf(32)) }
        val receipt = app.stageReceipt(row)
        val proof = "$key\n${row.name}\n${stage.identity()}\n${file.identity()}"
        receipt.writeText(proof)
        val unavailable = File(cache, "offline")
        app.cleanLegacyStage(row, unavailable)
        assertTrue(receipt.exists())
        val source = app.partial(row)
        assertTrue(runCatching {
            app.publishLegacyFile(row, source, data.size.toLong(), DownloadMedia.MP4, dir, unavailable)
        }.isFailure)
        assertEquals(proof, receipt.readText())
        app.cleanLegacyStage(row, cache)
        assertFalse(file.exists())
        assertFalse(receipt.exists())
    }

    @Test fun obsoleteGenerationCannotPublishAfterRetirement() = sample { row, dir, cache ->
        val source = app.partial(row)
        val replacement = TASK_PREFIX + UUID.randomUUID()
        check(app.updateDownload(row) { put("task_id", replacement); put("state", "paused") })
        try {
            app.publishLegacyFile(row, source, source.length(), DownloadMedia.MP4, dir, cache)
            fail("obsolete generation must not publish")
        } catch (_: IllegalStateException) { /* generation check rejected publication */ }
        assertTrue(dir.list()!!.isEmpty())
        assertTrue(cache.list()!!.isEmpty())
        assertArrayEquals(data, source.readBytes())
        assertEquals(replacement, app.findDownload(row.id)?.task)
    }

    @Test fun moveFailureLeavesNoVisiblePartialAndRetryPreservesExistingNames() = sample { row, dir, cache ->
        val prior = File(dir, row.name).apply { writeText("existing") }
        val source = app.partial(row)
        try {
            app.publishLegacyFile(row, source, source.length(), DownloadMedia.MP4, dir, cache) { stage, folder ->
                assertArrayEquals(data, File(stage, row.name).readBytes())
                assertTrue(folder.list()!!.isEmpty())
                assertEquals(listOf(prior), dir.walk().filter { it.isFile }.toList())
                throw IOException("interrupted before move")
            }
            fail("move must fail")
        } catch (e: IOException) {
            assertEquals("interrupted before move", e.message)
        }
        assertTrue(cache.list()!!.isEmpty())
        assertEquals(listOf(prior), dir.listFiles()!!.toList())
        val interrupted = checkNotNull(app.findDownload(row.id))
        assertFalse(app.recoverPublished(interrupted))
        assertArrayEquals(data, source.readBytes())
        app.publishLegacyFile(interrupted, source, source.length(), DownloadMedia.MP4, dir, cache)
        val done = checkNotNull(app.findDownload(row.id))
        assertTrue(done.complete)
        assertEquals("existing", prior.readText())
        assertArrayEquals(data, File(checkNotNull(Uri.parse(done.path).path)).readBytes())
        assertFalse(source.exists())
    }

    @Test fun destinationClaimedDuringMoveCannotOverwriteOrAdoptDifferentBytes() = sample { row, dir, cache ->
        val source = app.partial(row)
        val other = ByteArray(data.size) { 7 }
        try {
            app.publishLegacyFile(row, source, source.length(), DownloadMedia.MP4, dir, cache) { stage, folder ->
                File(folder, row.name).writeBytes(other)
                Os.rename(stage.absolutePath, folder.absolutePath)
            }
            fail("must not replace an occupied directory")
        } catch (_: ErrnoException) { /* a competing publisher won */ }
        val saved = checkNotNull(app.findDownload(row.id))
        assertFalse(app.recoverPublished(saved))
        assertArrayEquals(other, File(checkNotNull(Uri.parse(saved.path).path)).readBytes())
        assertArrayEquals(data, source.readBytes())
        assertFalse(checkNotNull(app.findDownload(row.id)).complete)
    }

    @Test fun interruptedAfterMoveRecoversVerifiedCopyWithoutPublishingTwice() = sample { row, dir, cache ->
        val source = app.partial(row)
        try {
            app.publishLegacyFile(row, source, source.length(), DownloadMedia.MP4, dir, cache) { stage, folder ->
                Os.rename(stage.absolutePath, folder.absolutePath)
                throw IOException("interrupted after move")
            }
            fail("expected interrupted commit")
        } catch (e: IOException) {
            assertEquals("interrupted after move", e.message)
        }
        val saved = checkNotNull(app.findDownload(row.id))
        assertFalse(saved.complete)
        assertTrue(app.recoverPublished(saved))
        val done = checkNotNull(app.findDownload(row.id))
        assertTrue(done.complete)
        assertEquals(saved.path, done.path)
        assertEquals(1, dir.list()!!.size)
        assertFalse(source.exists())
    }
}
