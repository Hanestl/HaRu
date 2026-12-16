package com.hanestl.flule34.downloads

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import com.hanestl.flule34.HaruApp
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// An existing tree grant is not ownership of any of its children. Only open a fresh ID for writing.
private suspend fun ContentResolver.newDocument(tree: Uri, name: String, media: DownloadMedia): Uri {
    require(tree.scheme == "content" && !tree.authority.isNullOrBlank() && tree.authority != MediaStore.AUTHORITY)
    require(DocumentsContract.isTreeUri(tree) && tree.pathSegments.size == 2)
    val root = DocumentsContract.getTreeDocumentId(tree)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
    val ids = query(children, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { cursor ->
        val existing = hashSetOf(root)
        val column = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
        while (cursor.moveToNext()) existing.add(cursor.getString(column) ?: throw IOException("Missing ID"))
        if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
            cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) throw IOException("Incomplete listing")
        existing
    } ?: throw IOException("Directory unavailable")
    val folder = DocumentsContract.buildDocumentUriUsingTree(tree, root)
    currentCoroutineContext().ensureActive()
    val target = DocumentsContract.createDocument(this, folder, media.mime, name)
        ?: throw IOException("Cannot create document")
    val id = DocumentsContract.getDocumentId(target)
    if (id.isBlank() || id in ids || target != DocumentsContract.buildDocumentUriUsingTree(tree, id)) {
        throw IOException("Not a new document in this tree")
    }
    return target
}

// Some providers return pipes and stale size columns. Verify the actual stream, including EOF.
internal suspend fun ContentResolver.matchesSource(uri: Uri, source: File, size: Long): Boolean {
    val input = openInputStream(uri) ?: throw IOException("Cannot read document")
    input.use { remote ->
        if (size == 0L) return remote.read() == -1
        DataInputStream(source.inputStream()).use { local ->
            val remoteBytes = ByteArray(64 * 1024)
            val localBytes = ByteArray(remoteBytes.size)
            var left = size
            while (left > 0) {
                currentCoroutineContext().ensureActive()
                val count = remote.read(remoteBytes, 0, minOf(left, remoteBytes.size.toLong()).toInt())
                if (count <= 0) return false
                local.readFully(localBytes, 0, count)
                // Unwritten tails are equal from initialization or the preceding comparison.
                if (!localBytes.contentEquals(remoteBytes)) return false
                left -= count
            }
            return remote.read() == -1
        }
    }
}

// Only for a fresh ID verified by newDocument. A provider may choose a different display name.
private suspend fun HaruApp.removeFreshEmptyDocument(
    target: Uri, source: File, type: String, expectedName: String? = null,
): Boolean = runCatching {
    val (name, size) = metadata(target) ?: return@runCatching false
    name.isNotBlank() && (expectedName == null || name == expectedName) && size == 0L &&
        contentResolver.getType(target) == type && contentResolver.matchesSource(target, source, 0) &&
        metadata(target) == (name to 0L) && DocumentsContract.deleteDocument(contentResolver, target)
}.getOrDefault(false)

internal suspend fun HaruApp.publishDocument(row: Download, tree: Uri, source: File, size: Long, media: DownloadMedia) {
    val requested = row.video.filename(row.quality, media)
    val target = contentResolver.newDocument(tree, requested, media)
    // Pin the new URI before the first provider read. An unavailable or non-empty ID must
    // stay associated with its row, even if the provider fails before opening the output.
    withContext(NonCancellable) {
        val pinned = updateDownload(row) {
            put("file_path", target.toString()); put("file_name", requested); put("total_bytes", size)
        }
        if (!pinned) {
            // A pause can retire this task while createDocument is still in the provider.
            removeFreshEmptyDocument(target, source, media.mime)
            error("Obsolete task")
        }
    }
    val (name, initial) = metadata(target) ?: throw IOException("Cannot verify destination")
    val type = contentResolver.getType(target) ?: throw IOException("Unknown document type")
    if (name.isBlank() || initial > 0 || type == Document.MIME_TYPE_DIR ||
        !contentResolver.matchesSource(target, source, 0)) throw IOException("Not an empty file")
    try {
        if (name != requested) check(updateDownload(row) { put("file_name", name) })
        copyInto(source, target)
    } catch (error: Exception) {
        // On cancellation leave the URI pinned for verification, without another blocking provider read.
        currentCoroutineContext().ensureActive()
        // Never delete a partial, a renamed item or an ambiguous target after interruption.
        withContext(NonCancellable) {
            if (removeFreshEmptyDocument(target, source, type, name)) {
                updateDownload(row) { putNull("file_path") }
            }
        }
        throw error
    }
    if (!contentResolver.matchesSource(target, source, size) || metadata(target) != (name to size)) {
        throw IOException("Cannot verify document copy")
    }
    currentCoroutineContext().ensureActive()
    withContext(NonCancellable) { commitDownload(row, target, name, size) }
}

internal suspend fun HaruApp.recoverDocument(row: Download, uri: Uri, tree: Uri?): Boolean {
    // A user can retry an inaccessible destination by selecting another tree or resetting to Downloads.
    if (tree == null || !DocumentsContract.isTreeUri(uri) || uri.authority != tree.authority ||
        DocumentsContract.getTreeDocumentId(uri) != DocumentsContract.getTreeDocumentId(tree)) return false
    val id = DocumentsContract.getDocumentId(uri)
    if (id == DocumentsContract.getTreeDocumentId(tree) || uri != DocumentsContract.buildDocumentUriUsingTree(tree, id)) return false
    val source = partial(row)
    if (row.name.isBlank() || !source.isFile || source.length() != row.total) return false
    val (name, size) = metadata(uri) ?: throw IOException("Document unavailable")
    if (size < 0) throw IOException("Document size unknown")
    if (name != row.name || !contentResolver.matchesSource(uri, source, row.total)) return false
    if (metadata(uri) != (name to row.total)) throw IOException("Document metadata changed")
    currentCoroutineContext().ensureActive()
    withContext(NonCancellable) { commitDownload(row, uri, name, row.total) }
    return true
}
