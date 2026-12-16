package com.hanestl.flule34.downloads

import com.hanestl.flule34.Stream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class MissingSource : IOException()

// If-Range accepts a strong entity-tag or an HTTP date, not a weak or damaged sidecar.
private val strongETag = Regex("\"[!#-~]*\"")
private val httpDate = DateTimeFormatter.RFC_1123_DATE_TIME.withResolverStyle(ResolverStyle.STRICT)

private fun String.isHttpDate() = length == 29 && endsWith(" GMT") &&
    runCatching { ZonedDateTime.parse(this, httpDate) }.isSuccess

internal class DownloadTransfer(
    private val client: OkHttpClient,
    private val file: File,
    private val validator: File,
) {
    suspend fun run(
        stream: Stream,
        progress: suspend (Long, Long) -> Unit,
        notify: suspend (Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val http = client.newBuilder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS).callTimeout(0, TimeUnit.MILLISECONDS).build()
        var previous: ByteRange? = null
        while (true) {
            ensureActive()
            val oldTag = validator.takeIf { it.isFile }?.readText()?.takeIf {
                strongETag.matches(it) || it.isHttpDate()
            }
            val offset = if (oldTag != null) file.length() else 0L
            if (previous != null && previous.endExclusive != offset) throw IOException("Partial changed")
            val request = Request.Builder().url(stream.url).apply {
                stream.headers.forEach { (name, value) -> header(name, value) }
                header("Accept-Encoding", "identity")
                removeHeader("Range")
                removeHeader("If-Range")
                if (offset > 0) {
                    header("Range", "bytes=$offset-")
                    header("If-Range", checkNotNull(oldTag))
                }
            }.build()
            val call = http.newCall(request)
            val cancel = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            val range = try {
                call.execute().use { response ->
                    writeResponse(response, offset, oldTag, previous?.total, progress, notify)
                }
            } finally {
                cancel.cancel()
            }
            if (range.endExclusive == range.total) break
            previous = range
        }
    }

    private fun discardPartial() {
        validator.delete()
        file.delete()
    }

    private suspend fun writeResponse(
        response: Response, offset: Long, oldTag: String?, expectedTotal: Long?,
        progress: suspend (Long, Long) -> Unit, notify: suspend (Int) -> Unit,
    ): ByteRange {
        if (response.code == 416) discardPartial()
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        val body = response.body ?: throw IOException("Empty response")
        val mime = body.contentType()?.toString().orEmpty().lowercase()
        if (mime.startsWith("text/") || "mpegurl" in mime || "json" in mime || "xml" in mime) throw MissingSource()
        val range = responseRange(response.code, response.header("Content-Range"), body.contentLength(), offset)
        if (range.offset == 0L) {
            val prefix = response.peekBody(512).string().removePrefix("\uFEFF").trimStart().lowercase()
            if (prefix.startsWith("#extm3u") || prefix.startsWith("<") || prefix.startsWith("{")) {
                throw MissingSource()
            }
        }
        val tag = response.header("ETag")?.takeIf(strongETag::matches)
            ?: response.header("Last-Modified")?.takeIf { it.isHttpDate() }
        if (range.offset > 0 && (tag != oldTag || expectedTotal != null && range.total != expectedTotal)) {
            discardPartial()
            throw IOException("Source changed")
        }
        if (range.endExclusive < range.total && tag == null) throw IOException("Missing range validator")
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(range.offset)
            out.seek(range.offset)
            if (range.offset == 0L) validator.writeText(tag.orEmpty())
            val input = body.byteStream()
            val buffer = ByteArray(64 * 1024)
            var saved = range.offset
            var at = elapsedMs()
            var notifiedAt = at
            progress(saved, range.total)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                // A retry can publish a part whose length already equals the reported total.
                // For chunked 206 responses verify EOF before writing the final bytes.
                val remaining = range.endExclusive - out.filePointer
                if (range.total > 0 && (count > remaining || count.toLong() == remaining && input.read() != -1)) {
                    out.setLength(range.offset)
                    throw IOException("Response exceeds range")
                }
                out.write(buffer, 0, count)
                val bytes = out.filePointer
                val now = elapsedMs()
                if (persistProgress(now - at, bytes - saved, range.total)) {
                    progress(bytes, range.total)
                    saved = bytes
                    at = now
                }
                if (now - notifiedAt >= 1500 && range.total > 0) {
                    notify((bytes * 100 / range.total).toInt())
                    notifiedAt = now
                }
            }
            val length = out.length()
            if (length == 0L || range.total > 0 && range.endExclusive != length) {
                if (range.endExclusive < range.total) out.setLength(range.offset)
                throw IOException("Truncated")
            }
            out.fd.sync()
            progress(length, range.total.takeIf { it > 0 } ?: length)
        }
        return range
    }

    private fun elapsedMs() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
}
