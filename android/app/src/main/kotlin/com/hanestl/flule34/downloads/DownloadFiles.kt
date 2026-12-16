package com.hanestl.flule34.downloads

import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.hanestl.flule34.HaruApp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*

internal fun HaruApp.partial(row: Download) = File(noBackupFilesDir, "${row.partKey}.part")
internal fun HaruApp.validator(row: Download) = File(noBackupFilesDir, "${row.partKey}.validator")
internal fun HaruApp.clearPartial(row: Download) {
    partial(row).delete()
    validator(row).delete()
}

private fun location(path: String) = if (path.startsWith("/")) Uri.fromFile(File(path)) else path.toUri()

internal class DownloadFileProvider : FileProvider()

// Accept item URIs from Downloads and older MediaStore file/video records, never collections.
private val mediaItemPath = Regex("/[A-Za-z0-9_-]+/(?:downloads|file|video/media)/[1-9][0-9]*")

private fun HaruApp.isDownloadItem(uri: Uri): Boolean {
    if (uri.scheme != "content") return false
    if (uri.authority == MediaStore.AUTHORITY) {
        return uri.query == null && uri.fragment == null && mediaItemPath.matches(uri.encodedPath.orEmpty())
    }
    if (!DocumentsContract.isDocumentUri(this, uri)) return false
    val type = contentResolver.getType(uri) ?: return false
    return type != DocumentsContract.Document.MIME_TYPE_DIR
}

internal fun HaruApp.externalVideoIntent(path: String, name: String = path): Intent? {
    val source = location(path)
    val uri = when (source.scheme) {
        "content" -> source.takeIf { isDownloadItem(it) }
        "file" -> {
            val file = File(source.path ?: return null).canonicalFile
            if (file.isDirectory) return null
            try {
                FileProvider.getUriForFile(this, "$packageName.downloads", file)
            } catch (_: IllegalArgumentException) { null }
        }
        else -> null
    } ?: return null
    val mime = if (name.endsWith(DownloadMedia.WEBM.suffix, true)) DownloadMedia.WEBM.mime else DownloadMedia.MP4.mime
    return Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}

internal fun HaruApp.metadata(uri: Uri): Pair<String, Long>? {
    if (uri.scheme == "file") {
        val file = File(uri.path ?: return null)
        return if (file.isFile && file.canRead()) file.name to file.length() else null
    }
    if (uri.scheme != "content") return null
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    val data = contentResolver.query(uri, columns, null, null, null)?.use { c ->
        if (!c.moveToFirst()) return null
        val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val size = c.getColumnIndex(OpenableColumns.SIZE)
        if (name < 0) return null
        c.getString(name).orEmpty() to if (size < 0 || c.isNull(size)) -1L else c.getLong(size)
    } ?: return null
    return contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
        data.first to (fd.statSize.takeIf { it >= 0 } ?: data.second)
    }
}

private fun HaruApp.confirmedMissing(file: File): Boolean {
    val parent = file.parentFile ?: return false
    // Scoped storage may hide existing files even in an otherwise readable directory.
    if (!parent.canonicalPath.startsWith(dataDir.canonicalPath + File.separator)) {
        if (Build.VERSION.SDK_INT >= 29 ||
            checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED ||
            Environment.getExternalStorageState(parent) !in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
        ) return false
    }
    return !file.exists() && parent.list()?.none { it == file.name } == true
}

internal fun HaruApp.fileStatus(row: Download): DownloadFileStatus {
    val uri = location(row.path)
    return try {
        val data = metadata(uri)
        if (data != null) return row.classifyFile(data.first, data.second)
        // A failed lookup is not proof of deletion on an unmounted volume or revoked tree.
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return DownloadFileStatus.UNAVAILABLE)
            if (confirmedMissing(file)) return DownloadFileStatus.INVALID
        }
        DownloadFileStatus.UNAVAILABLE
    } catch (_: IOException) {
        DownloadFileStatus.UNAVAILABLE
    } catch (_: RuntimeException) {
        DownloadFileStatus.UNAVAILABLE
    }
}

internal fun HaruApp.validFile(row: Download) = fileStatus(row) == DownloadFileStatus.VALID

internal fun HaruApp.removeFile(path: String): Boolean = runCatching {
    val uri = location(path)
    when {
        uri.scheme == "file" -> File(requireNotNull(uri.path)).let { it.isFile && it.delete() }
        !isDownloadItem(uri) -> false
        uri.authority == MediaStore.AUTHORITY -> contentResolver.delete(uri, null, null) > 0
        else -> DocumentsContract.deleteDocument(contentResolver, uri)
    }
}.getOrDefault(false)

@androidx.annotation.RequiresApi(29)
private fun HaruApp.createTarget(name: String, media: DownloadMedia): Uri {
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, media.mime)
        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_FOLDER")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    return contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("Cannot create download")
}

private suspend fun HaruApp.finishFile(
    row: Download, uri: Uri, size: Long, expectedName: String, publishPending: Boolean,
) {
    val (name, bytes) = metadata(uri) ?: throw IOException("File missing")
    if (name != expectedName || size != bytes || bytes <= 0) throw IOException("Download metadata changed")
    currentCoroutineContext().ensureActive()
    withContext(NonCancellable) {
        downloadPublications.withLock(row.id) {
            val current = findDownload(row.id)
            if (current == null || current.task != row.task || !current.active) return@withLock
            if (Build.VERSION.SDK_INT >= 29 && publishPending) {
                val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                if (contentResolver.update(uri, values, null, null) <= 0) throw IOException("Cannot publish")
            }
            commitDownload(row, uri, name, size)
        }
    }
}

internal suspend fun HaruApp.commitDownload(row: Download, uri: Uri, name: String, size: Long) {
    if (updateDownload(row) {
        put("state", "complete"); put("file_path", uri.toString()); put("file_name", name)
        put("bytes_downloaded", size); put("total_bytes", size); putNull("error_message")
        put("completed_at", System.currentTimeMillis() / 1000)
    }) {
        clearPartial(row)
        if (uri.scheme == "file") runCatching {
            MediaScannerConnection.scanFile(this, arrayOf(uri.path), null, null)
        }
    }
}

internal suspend fun HaruApp.publish(row: Download, tree: String?) {
    if (row.hasUnverifiedDocument) throw IOException("Copy requires confirmation")
    val source = partial(row)
    val size = source.length()
    val media = DownloadMedia.detect(source) ?: run {
        // A full-length error response must not be reused on every retry.
        clearPartial(row)
        throw MissingSource()
    }
    currentCoroutineContext().ensureActive()
    if (tree != null) return publishDocument(row, tree.toUri(), source, size, media)
    if (Build.VERSION.SDK_INT < 29) return publishLegacyFile(row, source, size, media)
    val target = createTarget(row.video.filename(row.quality, media), media)
    val name: String
    try {
        // Persist the exact URI before copying, so recovery never has to guess by file name.
        name = metadata(target)?.first ?: throw IOException("Cannot verify destination")
        check(updateDownload(row) {
            put("file_path", target.toString()); put("file_name", name); put("total_bytes", size)
        })
        copyInto(source, target)
    } catch (error: Exception) {
        // Only the freshly created target is ours. Do not roll back a completed publication.
        withContext(NonCancellable) {
            if (removeFile(target.toString())) updateDownload(row) { putNull("file_path") }
        }
        throw error
    }
    if (!contentResolver.matchesSource(target, source, size)) throw IOException("Cannot verify download copy")
    finishFile(row, target, size, name, publishPending = true)
}

internal suspend fun HaruApp.copyInto(source: File, target: Uri) {
    currentCoroutineContext().ensureActive()
    val output = contentResolver.openOutputStream(target, "w") ?: throw IOException("Not writable")
    output.use { sink -> source.inputStream().use { it.copyDownloadTo(sink) } }
}

// A stale path alone must never authorize overwriting a visible or third-party file.
internal fun HaruApp.ownedPending(uri: Uri, row: Download): Boolean {
    if (Build.VERSION.SDK_INT < 29 || uri.authority != MediaStore.AUTHORITY || !isDownloadItem(uri)) return false
    val columns = arrayOf(MediaStore.Downloads.IS_PENDING, MediaStore.Downloads.OWNER_PACKAGE_NAME,
        MediaStore.Downloads.DISPLAY_NAME)
    return contentResolver.query(uri, columns, null, null, null)?.use {
        it.moveToFirst() && it.getInt(0) == 1 && it.getString(1) == packageName &&
            row.name.isNotBlank() && it.getString(2) == row.name
    } == true
}

internal suspend fun HaruApp.recoverPublished(row: Download, tree: String? = downloadTree): Boolean {
    if (row.active && row.task.startsWith(TASK_PREFIX) && !cleanLegacyStage(row)) {
        throw IOException("Cannot verify prior staging file")
    }
    if (!row.active || row.path.isBlank() || !row.task.startsWith(TASK_PREFIX) || row.total <= 0) return false
    val uri = location(row.path)
    if (uri.scheme == "content" && uri.authority != MediaStore.AUTHORITY) {
        return recoverDocument(row, uri, tree?.toUri())
    }
    if (uri.scheme != "file" && !isDownloadItem(uri)) return false
    val source = partial(row)
    if (validFile(row)) {
        // A visible copy may have been replaced after publication but before the database commit.
        if (row.name.isBlank() || !source.isFile || source.length() != row.total ||
            !contentResolver.matchesSource(uri, source, row.total)) return false
        finishFile(row, uri, row.total, row.name, publishPending = ownedPending(uri, row))
        return true
    }
    // Process death between persisting the URI and finishing the copy. Keep the URI on
    // failure so the next attempt can repair the same pending entry.
    if (!ownedPending(uri, row)) return false
    if (source.length() != row.total) {
        if (!removeFile(row.path)) throw IOException("Cannot remove unfinished download")
        check(updateDownload(row) { putNull("file_path") })
        return false
    }
    copyInto(source, uri)
    if (!contentResolver.matchesSource(uri, source, row.total)) throw IOException("Cannot verify repaired copy")
    finishFile(row, uri, row.total, row.name, publishPending = true)
    return true
}
