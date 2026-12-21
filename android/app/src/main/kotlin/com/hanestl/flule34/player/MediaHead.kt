package com.hanestl.flule34.player

import com.hanestl.flule34.Stream
import com.hanestl.flule34.downloads.responseRange
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

// A single short-lived in-memory prefix. Do not persist media URLs, credentials or signed headers.
internal class MediaHead(
    val bytes: ByteArray, val total: Long, val validator: Pair<String, String>?,
    val allowDisk: Boolean = true,
) {
    fun validates(headers: Map<String, List<String>>, offset: Long = bytes.size.toLong(),
                  length: Long = total - offset): Boolean {
        val (name, value) = validator ?: return false
        fun header(field: String) = headers.entries.firstOrNull { it.key.equals(field, true) }?.value?.singleOrNull()
        if (header(name) != value || offset !in 0 until total || length <= 0 ||
            headers.keys.any { it.equals("icy-metaint", true) } ||
            header("Content-Encoding")?.equals("identity", true) == false) return false
        val contentLength = header("Content-Length")
        if (contentLength != null && contentLength.toLongOrNull() != length) return false
        val range = header("Content-Range") ?: return false
        return try {
            responseRange(206, range, length, offset).total == total
        } catch (_: IOException) { false }
    }
}

internal fun headLimit(metered: Boolean) = if (metered) 512 * 1024 else 2 * 1024 * 1024

internal val strongTag = Regex("\"[!#-~]*\"")
internal val modifiedDate = Regex("[A-Za-z]{3}, [0-9]{2} [A-Za-z]{3} [0-9]{4} [0-9:]{8} GMT")

// Only progressive sources. A manifest or HTML error page must never become playable bytes.
internal suspend fun readMediaHead(client: Call.Factory, stream: Stream, limit: Int): MediaHead? {
    val url = stream.url.toHttpUrlOrNull() ?: return null
    val path = url.encodedPath.lowercase().trimEnd('/')
    if (!(path.endsWith(".mp4") || path.endsWith(".webm"))) return null
    require(limit in 1..headLimit(false))
    val request = Request.Builder().url(url).apply {
        stream.headers.forEach { (name, value) -> header(name, value) }
        header("Accept-Encoding", "identity")
        header("Icy-MetaData", "1")
        header("Range", "bytes=0-${limit - 1}")
    }.build()
    return suspendCancellableCoroutine { pending ->
        val call = client.newCall(request)
        pending.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = pending.resume(null)
            override fun onResponse(call: Call, response: Response) {
                val head = try { response.use { it.mediaHead(limit) } }
                catch (_: IOException) { null }
                pending.resume(head)
            }
        })
    }
}

private fun Response.mediaHead(limit: Int): MediaHead? {
    if (!isSuccessful || header("icy-metaint") != null ||
        header("Content-Encoding")?.equals("identity", true) == false) return null
    val mime = body.contentType()?.let { "${it.type}/${it.subtype}" }
    if (mime != null && mime !in setOf("video/mp4", "video/webm", "application/octet-stream")) return null
    val range = responseRange(code, header("Content-Range"), body.contentLength(), 0)
    // A 200 server ignoring Range is only usable if the complete file fits our cap.
    if (range.endExclusive !in 1..limit.toLong()) return null
    val validator = header("ETag")?.takeIf(strongTag::matches)?.let { "ETag" to it }
        ?: header("Last-Modified")?.takeIf(modifiedDate::matches)?.let { "Last-Modified" to it }
    if (range.endExclusive < range.total && validator == null) return null
    val bytes = ByteArray(range.endExclusive.toInt())
    body.source().readFully(bytes)
    if (!body.source().exhausted()) return null
    if (bytes.size < 8 || (String(bytes, 4, 4, Charsets.US_ASCII) != "ftyp" &&
            !(bytes[0] == 0x1a.toByte() && bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xdf.toByte() && bytes[3] == 0xa3.toByte()))) return null
    return MediaHead(bytes, range.total, validator, !cacheControl.noStore)
}
