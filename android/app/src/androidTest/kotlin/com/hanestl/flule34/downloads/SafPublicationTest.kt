package com.hanestl.flule34.downloads

import android.app.Instrumentation
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class SafPublicationTest {
    private val content = byteArrayOf(0, 0, 0, 16) + "ftypisom0000".toByteArray()
    private val tree = DocumentsContract.buildTreeDocumentUri("test.haru.documents", "root")
    private lateinit var provider: TestDocuments
    private lateinit var app: HaruApp
    private suspend fun current() = checkNotNull(app.findDownload("record"))

    // Exercise real DocumentsContract calls without registering a provider or touching public files.
    private fun sample(test: suspend (Download) -> Unit) = runBlocking(Dispatchers.IO) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        check(target.packageName.endsWith(".nativedebug"))
        val dir = File(target.cacheDir, UUID.randomUUID().toString())
        check(dir.mkdir())
        try {
            provider = TestDocuments(dir)
            val context = object : ContextWrapper(target) {
                private val resolver = ContentResolver.wrap(provider)
                override fun getContentResolver() = resolver
                override fun getDir(name: String, mode: Int) = dir
                override fun getNoBackupFilesDir() = dir
                override fun revokeUriPermission(uri: Uri, modeFlags: Int) = Unit
            }
            provider.attachInfo(context, ProviderInfo().apply {
                authority = tree.authority
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = readPermission
            })
            app = Instrumentation.newApplication(HaruApp::class.java, context) as HaruApp
            app.store.use { store ->
                store.transaction { db ->
                    db.execSQL("INSERT INTO user_accounts(user_id) VALUES(?)", arrayOf(OWNER))
                    db.execSQL("""
                        INSERT INTO download_records (id, user_id, video_id, title, quality, state, task_id,
                            file_name, bytes_downloaded, total_bytes)
                        VALUES ('record', ?, '42', 'Test', '720p', 'running', 'native:task', 'test.mp4', ${content.size}, ${content.size})
                    """, arrayOf(OWNER))
                }
                val row = current()
                app.partial(row).writeBytes(content)
                app.validator(row).writeText("etag")
                test(row)
            }
        } finally {
            check(dir.deleteRecursively())
        }
    }

    private suspend fun interrupted(row: Download, bytes: ByteArray): Download {
        provider.createDocument("root", "video/mp4", row.name)
        provider.file("1").writeBytes(bytes)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "1")
        check(app.updateDownload(row) { put("file_path", uri.toString()); put("file_name", provider.name) })
        return current()
    }

    private suspend fun expectFailure(row: Download, block: suspend () -> Unit) {
        val failure = runCatching { block() }.exceptionOrNull()
        assertTrue("Unexpected result: $failure", failure is IOException || failure is SecurityException)
        assertFalse(current().complete)
        assertArrayEquals(content, app.partial(row).readBytes())
        assertEquals("etag", app.validator(row).readText())
    }

    @Test fun sequentialProviderUsesActualNameAndUri() = sample { row ->
        provider.pipe = true
        app.publish(row, tree.toString())
        val done = current()
        assertTrue(done.complete)
        assertEquals(provider.name, done.name)
        assertEquals(DocumentsContract.buildDocumentUriUsingTree(tree, "1").toString(), done.path)
        assertArrayEquals(content, provider.file("1").readBytes())
        assertFalse(app.partial(row).exists())
        assertFalse(app.validator(row).exists())
    }

    private suspend fun pauseDuringCreate(row: Download, onCreated: (File) -> Unit = {}) {
        // Retire the generation after the provider creates the file but before it returns the ID.
        provider.beforeCreateReturns = { file ->
            onCreated(file)
            runBlocking {
                check(app.updateDownload(row, activeOnly = true) {
                    put("task_id", "native:retired"); put("state", "paused")
                })
            }
        }
        val failure = runCatching { app.publish(row, tree.toString()) }.exceptionOrNull()
        assertEquals(row.copy(task = "native:retired", state = "paused"), current())
        assertEquals(0, provider.writes)
        assertArrayEquals(content, app.partial(row).readBytes())
        assertEquals("etag", app.validator(row).readText())
        assertTrue("Unexpected result: $failure", failure is IllegalStateException)
    }

    @Test fun pauseBeforeCreateReturnsRemovesFreshEmptyDocument() = sample { row ->
        pauseDuringCreate(row)
        assertEquals(1, provider.deletes)
        assertFalse(provider.file("1").exists())
    }

    @Test fun pauseBeforeCreateReturnsPreservesNonEmptyDocument() = sample { row ->
        val other = byteArrayOf(42)
        pauseDuringCreate(row) { it.writeBytes(other) }
        assertEquals(0, provider.deletes)
        assertArrayEquals(other, provider.file("1").readBytes())
    }

    @Test fun oldEmptyIdIsNeitherWrittenNorDeleted() = sample { row ->
        provider.createDocument("root", "video/mp4", row.name)
        provider.reuse = true
        expectFailure(row) { app.publish(row, tree.toString()) }
        assertTrue(provider.file("1").isFile)
        assertEquals(0, provider.writes)
        assertEquals(0, provider.deletes)
    }

    @Test fun completedCopyRecoversWithoutOpeningForWrite() = sample { row ->
        val saved = interrupted(row, content)
        val original = documentTree(saved.path)
        assertEquals(tree.toString(), original)
        assertTrue(app.recoverPublished(saved, original))
        assertTrue(current().complete)
        assertEquals(saved.path, current().path)
        assertEquals(0, provider.writes)
        assertFalse(app.partial(row).exists())
    }

    @Test fun interruptedCopyRequiresConfirmationBeforeCreatingANewDocument() = sample { row ->
        val prefix = content.copyOf(2)
        val saved = interrupted(row, prefix)
        assertFalse(app.recoverPublished(saved, tree.toString()))
        expectFailure(row) { app.publish(saved, tree.toString()) }
        assertEquals(saved, current())
        assertFalse(provider.file("2").exists())
        check(app.updateDownload(saved) { put("state", "failed") })
        val failed = current()
        check(app.restart(failed) { _, _ -> })
        assertEquals(saved.path, current().path)
        check(app.updateDownload(current()) { put("state", "failed") })
        assertFalse(app.restart(failed, confirmUnavailable = true) { _, _ -> })
        check(app.restart(current(), confirmUnavailable = true) { _, _ -> })
        assertTrue(current().path.isBlank())
        app.publish(current(), tree.toString())
        assertTrue(current().complete)
        assertNotEquals(saved.path, current().path)
        assertArrayEquals(prefix, provider.file("1").readBytes())
        assertArrayEquals(content, provider.file("2").readBytes())
    }

    @Test fun webmUsesRealContainerForNameAndProviderMime() = sample { row ->
        val webm = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0x87.toByte(),
            0x42, 0x82.toByte(), 0x84.toByte()) + "webm".toByteArray()
        app.partial(row).writeBytes(webm)
        provider.name = "provider.webm"
        app.publish(row, tree.toString())
        assertEquals("video/webm", provider.lastMime)
        assertTrue(provider.requested.endsWith(".webm"))
        assertEquals(provider.name, current().name)
        assertArrayEquals(webm, provider.file("1").readBytes())
    }

    @Test fun grantsCoverAllReferencesUntilTheLastRowIsRemoved() = sample { row ->
        val original = tree.toString()
        val other = DocumentsContract.buildTreeDocumentUri("test.haru.documents", "other").toString()
        val saved = interrupted(row, content)
        val managed = setOf(original, other)
        assertTrue(unusedTrees(managed, null, listOf(row)).isEmpty())
        for (state in listOf("paused", "failed", "complete")) {
            assertTrue(unusedTrees(managed, other, listOf(saved.copy(state = state))).isEmpty())
        }
        assertEquals(setOf(original), unusedTrees(managed, other, emptyList()))
        assertEquals(managed, unusedTrees(managed, null, emptyList()))
    }

    @Test fun sameNameAndSizeDoNotProveOwnership() = sample { row ->
        val other = content.reversedArray()
        val saved = interrupted(row, other)
        assertFalse(app.recoverPublished(saved, tree.toString()))
        assertArrayEquals(other, provider.file("1").readBytes())
        assertArrayEquals(content, app.partial(row).readBytes())
        assertEquals(saved, current())
    }

    @Test fun renamedDocumentIsPreserved() = sample { row ->
        val saved = interrupted(row, content)
        provider.name = "renamed.mp4"
        assertFalse(app.recoverPublished(saved, tree.toString()))
        assertEquals(saved, current())
        assertArrayEquals(content, provider.file("1").readBytes())
    }

    @Test fun revokedGrantAllowsRetryElsewhereOrAfterRegrant() = sample { row ->
        val saved = interrupted(row, content)
        provider.denied = true
        expectFailure(saved) { app.recoverPublished(saved, tree.toString()) }
        assertEquals(saved, current())
        assertFalse(app.recoverPublished(saved, null))
        provider.denied = false
        assertTrue(app.recoverPublished(saved, tree.toString()))
        assertTrue(current().complete)
    }

    @Test fun diskFullOnlyRollsBackFreshEmptyDocument() = sample { row ->
        provider.full = true
        expectFailure(row) { app.publish(row, tree.toString()) }
        assertEquals(1, provider.deletes)
        assertTrue(current().path.isBlank())
        provider.full = false
        app.publish(current(), tree.toString())
        assertTrue(current().complete)
    }

    @Test fun unknownPipeSizeKeepsSourceAndUriUntilVerifiable() = sample { row ->
        provider.pipe = true
        provider.unknown = true
        expectFailure(row) { app.publish(row, tree.toString()) }
        val saved = current()
        assertTrue(saved.path.isNotBlank())
        expectFailure(saved) { app.recoverPublished(saved, tree.toString()) }
        provider.unknown = false
        assertTrue(app.recoverPublished(saved, tree.toString()))
        assertEquals(1, provider.writes)
    }

    @Test fun falseSizeFromPipeCannotHideTruncation() = sample { row ->
        provider.pipe = true
        provider.shortRead = true
        expectFailure(row) { app.publish(row, tree.toString()) }
        assertEquals(0, provider.deletes)
        assertFalse(app.recoverPublished(current(), tree.toString()))
        assertArrayEquals(content, app.partial(row).readBytes())
    }
}

private class TestDocuments(private val dir: File) : DocumentsProvider() {
    var name = "provider (1).mp4"
    var lastMime = "video/mp4"
    var requested = ""
    var denied = false
    var reuse = false
    var beforeCreateReturns: ((File) -> Unit)? = null
    var full = false
    var pipe = false
    var unknown = false
    var shortRead = false
    var writes = 0
    var deletes = 0
    private var last = 0
    fun file(id: String) = File(dir, "document-$id")

    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?) = MatrixCursor(arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        parentDocumentId == "root" && file(documentId).isFile

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
        MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID)).apply {
            for (id in 1..last) if (file(id.toString()).exists()) addRow(arrayOf(id.toString()))
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): MatrixCursor {
        if (denied) throw SecurityException("revoked")
        val columns = projection ?: arrayOf(Document.COLUMN_MIME_TYPE)
        val values = columns.map { column ->
            when (column) {
                Document.COLUMN_DISPLAY_NAME -> name
                Document.COLUMN_SIZE -> if (unknown) null else file(documentId).length()
                Document.COLUMN_MIME_TYPE -> lastMime
                else -> null
            }
        }
        return MatrixCursor(columns).apply { addRow(values) }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (reuse) return "1"
        lastMime = mimeType
        requested = displayName
        val id = (++last).toString()
        check(file(id).createNewFile())
        beforeCreateReturns?.invoke(file(id))
        return id
    }

    override fun deleteDocument(documentId: String) {
        deletes++
        check(file(documentId).delete())
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") {
            writes++
            if (full) throw FileNotFoundException("ENOSPC")
        } else if (pipe) {
            val (read, write) = ParcelFileDescriptor.createPipe()
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { sink ->
                val bytes = file(documentId).readBytes()
                sink.write(bytes, 0, if (shortRead) bytes.size / 2 else bytes.size)
            }
            return read
        }
        return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
    }
}
