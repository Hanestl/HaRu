package com.hanestl.flule34.downloads

import com.hanestl.flule34.*
import java.io.IOException
import java.util.UUID

internal const val OWNER = "__flule34_device__"
internal const val PUBLIC_FOLDER = "Flule34"
internal const val TASK_PREFIX = "native:"
internal val activeDownloadStates = setOf("queued", "running", "waiting_to_retry")

internal data class Download(
    val id: String, val task: String, val video: Video, val quality: String,
    val name: String, val state: String, val bytes: Long, val total: Long,
    val path: String, val error: String,
) {
    val active get() = state in activeDownloadStates
    val complete get() = state == "complete"
    val connecting get() = state == "running" && bytes < 64 * 1024
    val progress get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else null
    val partKey get() = UUID.nameUUIDFromBytes(id.toByteArray()).toString()
    fun matches(actualName: String?, actualSize: Long): Boolean =
        actualSize > 0 && (name.isBlank() || name == actualName) && (total <= 0 || total == actualSize)
}

internal enum class DownloadFileStatus { VALID, INVALID, UNAVAILABLE }

internal val Download.storedBytes: Long get() = if (total > 0) total else bytes.coerceAtLeast(0L)

internal data class DownloadSummary(val completed: Int, val bytes: Long)

internal data class RemovalResult(val matched: Int, val deleted: Int) {
    init { require(deleted in 0..matched) }
    val failed get() = matched - deleted

    val messageId get() = when {
        matched == 0 -> R.string.downloads_no_match
        failed > 0 -> R.string.downloads_partial_result
        else -> R.string.downloads_removed
    }
}

internal fun List<Download>.downloadSummary(): DownloadSummary {
    val finished = filter { it.complete }
    return DownloadSummary(finished.size, finished.sumOf { it.storedBytes })
}

internal fun Download.displayProgress(status: DownloadFileStatus?): Float? = when {
    complete && (path.isBlank() || status == DownloadFileStatus.INVALID) -> 0f
    complete -> 1f
    connecting -> null
    else -> progress
}

// A missing path permits a manual retry, not automatic removal of the record.
internal fun Download.canRetry(status: DownloadFileStatus?, confirmUnavailable: Boolean = false): Boolean =
    !active && (!complete || path.isBlank() || status == DownloadFileStatus.INVALID ||
        (confirmUnavailable && status == DownloadFileStatus.UNAVAILABLE))

internal fun Download.classifyFile(actualName: String, actualSize: Long): DownloadFileStatus = when {
    actualSize < 0 || actualName.isBlank() -> DownloadFileStatus.UNAVAILABLE
    matches(actualName, actualSize) -> DownloadFileStatus.VALID
    else -> DownloadFileStatus.INVALID
}

internal val Video.storageKey get() = if (site == Site.HANIME) "hanime1:$id" else id
private val Video.sourceKey get() = if (site == Site.HANIME) "hanime1_$id" else id

internal fun restoreVideo(key: String, title: String, thumbnail: String): Video {
    val site = if (key.startsWith("hanime1:")) Site.HANIME else Site.R34
    val id = key.substringAfter(':')
    val path = if (site == Site.HANIME) "/watch?v=$id" else "/video/$id/video/"
    return Video(site, id, title, site.base.trimEnd('/') + path, thumbnail)
}

internal fun Video.recordId(quality: String): String {
    val safe = quality.trim().replace(Regex("[^0-9A-Za-z]+"), "_")
    return "flule34_${sourceKey}_$safe"
}

private fun safeName(text: String) = text.replace(Regex("""[<>:"/\\|?*\p{Cntrl}]"""), "_")
    .replace(Regex("\\s+"), " ").trim().trim('.').trim()

private fun String.limitName(chars: Int, bytes: Int): String {
    var result = take(chars)
    while (result.toByteArray().size > bytes || result.lastOrNull()?.isHighSurrogate() == true) {
        result = result.dropLast(1)
    }
    return result.trim()
}

internal fun Video.filename(quality: String, media: DownloadMedia = DownloadMedia.MP4): String {
    val suffix = "_${safeName(sourceKey).limitName(56, 60)}_${safeName(quality).limitName(24, 36)}${media.suffix}"
    val text = safeName(title).limitName(72, 240 - suffix.toByteArray().size).ifEmpty { "video" }
    return text + suffix
}

internal fun persistProgress(elapsed: Long, delta: Long, total: Long): Boolean =
    delta > 0 && (elapsed >= 500 || delta >= 1024 * 1024 || total > 0 && delta * 100 >= total)

internal data class ByteRange(val offset: Long, val total: Long, val endExclusive: Long = total)

// An ignored Range (200) must truncate the partial file, never append a second copy.
internal fun responseRange(code: Int, header: String?, length: Long, requested: Long): ByteRange {
    if (code == 200) return ByteRange(0, length.coerceAtLeast(0))
    val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)", RegexOption.IGNORE_CASE)
        .matchEntire(header.orEmpty().trim())
    if (code != 206 || match == null) throw IOException("Unexpected response range")
    val (first, last, size) = match.destructured
    val total = size.toLongOrNull() ?: throw IOException("Invalid size")
    val end = last.toLongOrNull() ?: throw IOException("Invalid range end")
    if (first.toLongOrNull() != requested || end < requested || end >= total ||
        (length >= 0 && length != end - requested + 1)
    ) throw IOException("Inconsistent response range")
    return ByteRange(requested, total, end + 1)
}

// Playback can tolerate incomplete legacy metadata. File deletion cannot.
internal fun Download.canDeleteFile(selection: Download): Boolean =
    complete && selection.complete && id == selection.id && task == selection.task &&
        path.isNotBlank() && path == selection.path && name.isNotBlank() && name == selection.name &&
        total > 0 && total == selection.total

// Old plugin jobs cannot be resumed by WorkManager. Never guess a path or restart them on launch.
internal fun Download.legacyRecovery(valid: (Download) -> Boolean): String? {
    if (!active || task.startsWith(TASK_PREFIX)) return null
    return if (path.isNotBlank() && name.isNotBlank() && total > 0 && valid(this)) "complete" else "paused"
}
