package com.hanestl.flule34.downloads

import android.net.Uri
import android.os.Environment
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.hanestl.flule34.HaruApp
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Suppress("DEPRECATION")
internal fun publicDownloads() =
    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), PUBLIC_FOLDER)

private fun StructStat.identity() = "$st_dev:$st_ino"

private fun File.stillOwns(identity: String): Boolean = runCatching {
    Os.lstat(absolutePath).identity() == identity
}.getOrDefault(false)

internal fun HaruApp.stageReceipt(row: Download) = File(noBackupFilesDir, "${row.partKey}.stage")

// A previous process may have died while copying. Never sweep by name or trust an
// external path alone. Require the private receipt, both identities and the source prefix.
internal suspend fun HaruApp.cleanLegacyStage(row: Download, cache: File? = externalCacheDir) {
    val receipt = stageReceipt(row)
    if (cache == null || !receipt.isFile) return
    try {
        val lines = receipt.readLines()
        if (lines.size != 4) return
        val (key, name, parent, identity) = lines
        if (UUID.fromString(key).toString() != key || name != File(name).name || name in setOf("", ".", "..")) return
        val stage = File(cache, ".publish-$key")
        val file = File(stage, name)
        if (!stage.stillOwns(parent) || !file.stillOwns(identity)) return
        val source = partial(row)
        val length = file.length()
        if (!source.isFile || source.length() < length || !contentResolver.matchesSource(Uri.fromFile(file), source, length)) return
        if (stage.stillOwns(parent) && file.stillOwns(identity) && file.delete()) stage.delete()
    } catch (e: kotlinx.coroutines.CancellationException) {
        // Keep the receipt for the next attempt.
        throw e
    } catch (_: Exception) {
        // An unavailable volume or an incomplete receipt is not permission to remove anything.
    } finally {
        if (currentCoroutineContext().isActive) receipt.delete()
    }
}

// On API 24–28 rename can replace a regular file and emulated storage need not support
// hard links. Move a complete directory instead: rename cannot replace a file or a
// non-empty directory. Never fall back to streaming into a visible destination.
internal suspend fun HaruApp.publishLegacyFile(
    row: Download, source: File, size: Long, media: DownloadMedia,
    directory: File = publicDownloads(), cache: File = externalCacheDir ?: throw IOException("Storage unavailable"),
    move: (File, File) -> Unit = { from, to -> Os.rename(from.absolutePath, to.absolutePath) },
) {
    cleanLegacyStage(row, cache)
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create directory")
    val key = UUID.randomUUID().toString()
    val stage = File(cache, ".publish-$key")
    val folder = File(directory, key)
    val name = row.video.filename(row.quality, media)
    val staged = File(stage, name)
    val target = Uri.fromFile(File(folder, name))
    if (!stage.mkdir()) throw IOException("Cannot stage download")
    val parent = Os.lstat(stage.absolutePath).identity()
    val receipt = stageReceipt(row)
    var identity: String? = null
    var moved = false
    try {
        val fd = Os.open(staged.absolutePath, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL,
            OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        try {
            identity = Os.fstat(fd).identity()
            receipt.writeText("$key\n$name\n$parent\n$identity")
            FileOutputStream(fd).use { out ->
                source.inputStream().use { it.copyDownloadTo(out) }
                fd.sync()
            }
        } finally {
            if (fd.valid()) Os.close(fd)
        }
        currentCoroutineContext().ensureActive()
        downloadPublications.withLock(row.id) {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                check(updateDownload(row, activeOnly = true) {
                    put("file_path", target.toString()); put("file_name", name); put("total_bytes", size)
                })
                if (!stage.stillOwns(parent) || !staged.stillOwns(checkNotNull(identity)) ||
                    staged.length() != size || stage.list()?.singleOrNull() != name) throw IOException("Staging changed")
                // mkdir reserves an empty directory without replacing even an empty pre-existing one.
                if (!folder.mkdir()) throw IOException("Destination occupied")
                val reserved = Os.lstat(folder.absolutePath).identity()
                try {
                    move(stage, folder)
                    moved = true
                } finally {
                    if (!moved && folder.stillOwns(reserved)) folder.delete() // only succeeds while empty
                }
                commitDownload(row, target, name, size)
            }
        }
    } finally {
        receipt.delete()
        // Never sweep old cache entries or delete any public file on an ambiguous failure.
        if (!moved && stage.stillOwns(parent)) {
            identity?.let { if (staged.stillOwns(it)) staged.delete() }
            stage.delete()
        }
    }
}
