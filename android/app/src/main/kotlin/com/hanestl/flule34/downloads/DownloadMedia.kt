package com.hanestl.flule34.downloads

import com.hanestl.flule34.Stream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal val Stream.downloadable: Boolean
    get() {
        val source = url.toHttpUrlOrNull() ?: return false
        if (!source.isHttps || quality.trim().uppercase() in setOf("HLS", "DASH")) return false
        // Signed CDN endpoints need not have an extension. Confirm their contents before publishing.
        val path = source.pathSegments.joinToString("/").trimEnd('/').lowercase()
        return !path.endsWith(".m3u8") && !path.endsWith(".m3u") && !path.endsWith(".mpd")
    }

internal enum class DownloadMedia(val suffix: String, val mime: String) {
    MP4(".mp4", "video/mp4"), WEBM(".webm", "video/webm");

    companion object {
        // Neither a generic CDN Content-Type nor a file extension identifies the container.
        fun detect(file: File): DownloadMedia? {
            val bytes = ByteArray(minOf(file.length(), 4096L).toInt())
            if (bytes.size < 12) return null
            file.inputStream().use { java.io.DataInputStream(it).readFully(bytes) }
            val header = String(bytes, Charsets.ISO_8859_1)
            // EBML DocType element, length four. Matroska shares the EBML signature.
            if (header.startsWith("\u001a\u0045\u00df\u00a3")) {
                return WEBM.takeIf { "\u0042\u0082\u0084webm" in header }
            }
            // Check major and compatible brands, not just ftyp (also used by HEIF and AVIF).
            if (!header.startsWith("ftyp", 4)) return null
            val size = java.nio.ByteBuffer.wrap(bytes).int
            if (size < 16 || size > file.length()) return null
            for (offset in 8..(minOf(size, bytes.size) - 4) step 4) {
                if (offset == 12) continue // minor_version
                val brand = header.substring(offset, offset + 4)
                if (brand.startsWith("iso") || brand in setOf("mp41", "mp42", "avc1", "M4V ", "dash", "MSNV")) return MP4
            }
            return null
        }
    }
}

// The transfer and publication can use different devices. Check cancellation between blocking calls.
internal suspend fun InputStream.copyDownloadTo(sink: OutputStream) {
    val buffer = ByteArray(128 * 1024)
    val context = currentCoroutineContext()
    while (true) {
        context.ensureActive()
        val count = read(buffer)
        if (count < 0) return
        context.ensureActive()
        sink.write(buffer, 0, count)
    }
}
