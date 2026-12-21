package com.hanestl.flule34.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadataMutations
import com.hanestl.flule34.downloads.responseRange
import java.io.File
import java.io.IOException
import okio.ByteString.Companion.encodeUtf8

// The signed URI is used solely for network requests. Strong validators allow refreshed
// query strings for the same rendition. A modification time alone is scoped to the exact URL.
internal class MediaVersion(private val tag: String, val total: Long, private val binding: String) {
    fun matches(other: MediaVersion?) = other != null && total == other.total && tag == other.tag && binding == other.binding
    fun key(prefix: String) = prefix + "$binding|$total|$tag".encodeUtf8().sha256().hex()
}

internal fun mediaVersion(url: String, headers: Map<String, List<String>>, position: Long): MediaVersion? {
    fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.singleOrNull()
    val mime = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
    val file = url.substringBefore('?').substringBefore('#').trimEnd('/').lowercase()
    val binaryVideo = mime == "application/octet-stream" && (file.endsWith(".mp4") || file.endsWith(".webm"))
    if (!(binaryVideo || mime == "video/mp4" || mime == "video/webm") || header("icy-metaint") != null ||
        header("Content-Encoding")?.equals("identity", true) == false ||
        headers.any { (name, values) -> name.equals("Cache-Control", true) &&
            values.any { it.contains("no-store", true) } }) return null
    val range = header("Content-Range")
    val length = header("Content-Length")?.toLongOrNull() ?: -1
    val total = if (range == null) length else try {
        responseRange(206, range, length, position).total
    } catch (_: IOException) { return null }
    if (total <= position) return null
    val etag = header("ETag")?.takeIf { strongTag.matches(it) }
    val tag = etag ?: header("Last-Modified")?.takeIf { modifiedDate.matches(it) } ?: return null
    return MediaVersion(tag, total, if (etag != null) url.substringBefore('?') else url)
}

// A writer already open when the user clears data may finish after removeResource().
// Reject its commit under the same lock. CacheDataSource always sees the requested URI,
// so its redirect metadata cannot store expiring CDN URLs.
@androidx.annotation.OptIn(UnstableApi::class)
private class GuardedCache(
    private val store: Cache, private val active: () -> Boolean, private val space: () -> Boolean,
) : Cache by store {
    override fun startFile(key: String, position: Long, length: Long): File = synchronized(store) {
        if (!active() || !space()) throw Cache.CacheException("Media cache unavailable")
        store.startFile(key, position, length)
    }

    override fun commitFile(file: File, length: Long) = synchronized(store) {
        if (active()) store.commitFile(file, length) else { file.delete(); Unit }
    }

    override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
        // No response URI or response headers are ever persisted. Length is supplied on open.
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackDataSource(
    private val upstream: DataSource, private val prefix: String, private val url: String,
    private val head: MediaHead?, private val store: () -> Cache?, private val sameOwner: () -> Boolean,
    private val active: () -> Boolean, private val space: () -> Boolean,
) : DataSource {
    private var current: DataSource = upstream
    private var request: DataSpec? = null
    private var consumed = 0L
    private var opened = false
    private var confirmed: MediaVersion? = null
    private var until = 0L
    override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)
    override fun getUri(): Uri? = current.uri
    override fun getResponseHeaders() = current.responseHeaders

    override fun open(dataSpec: DataSpec): Long {
        if (!sameOwner()) throw IOException("Playback account changed")
        request = dataSpec
        consumed = 0
        if (!active() || dataSpec.uri.toString() != url || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET ||
            dataSpec.httpRequestHeaders.any { (name, value) -> !name.equals("Icy-MetaData", true) || value != "1" }
        ) return direct(dataSpec)
        val cache = store() ?: return direct(dataSpec)
        val now = android.os.SystemClock.elapsedRealtime()
        val version = confirmed?.takeIf { now < until } ?: identify(cache, dataSpec)?.also {
            confirmed = it
            until = now + 30_000L
        } ?: return if (opened) initialLength else direct(dataSpec)
        if (dataSpec.position >= version.total || !active()) {
            return if (opened) initialLength else direct(dataSpec)
        }
        val key = version.key(prefix)
        val checked = object : DataSource by upstream {
            override fun getUri(): Uri = dataSpec.uri
            override fun open(spec: DataSpec): Long {
                if (!sameOwner()) throw IOException("Playback account changed")
                if (opened && spec.position == dataSpec.position) return initialLength
                closeUpstream()
                val count = direct(spec)
                val inMemory = head != null && spec.position < head.bytes.size
                if (!inMemory && !version.matches(mediaVersion(url, upstream.responseHeaders, spec.position))) {
                    throw IOException("Media version changed during playback")
                }
                return count
            }
            override fun close() = closeUpstream()
        }
        // Do not admit bytes from a different version, even across several open/seek calls.
        val spec = dataSpec.buildUpon().setKey(key)
            .setLength(minOf(version.total - dataSpec.position,
                dataSpec.length.takeUnless { it == C.LENGTH_UNSET.toLong() } ?: Long.MAX_VALUE))
            .setFlags(dataSpec.flags or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()
        current = CacheDataSource.Factory().setCache(GuardedCache(cache, active, space))
            .setUpstreamDataSourceFactory { checked }.createDataSource()
        return try {
            current.open(spec)
            if (dataSpec.length == C.LENGTH_UNSET.toLong()) spec.length else dataSpec.length
        } catch (failure: IOException) {
            if (!failure.isStorageError()) throw failure
            bypass(dataSpec)
        }
    }

    private var initialLength = 0L

    private fun identify(cache: Cache, spec: DataSpec): MediaVersion? {
        // The anonymous prefix is useful only after the signed-in stream was selected. Avoid
        // adding a validation round trip before its first frame. Tail checks stay in HeadDataSource.
        val expected = head?.validator?.let { (field, tag) ->
            MediaVersion(tag, head.total, if (field == "ETag") url.substringBefore('?') else url)
        }
        if (head != null && spec.position < head.bytes.size && confirmed == null) return expected
        // On a cold miss use the playback response itself. Replays require an online access
        // and version check before exposing any cached byte, including after process death.
        fun useGet(): MediaVersion? {
            initialLength = direct(spec)
            return mediaVersion(url, upstream.responseHeaders, spec.position)
        }
        if (cache.keys.none { it.startsWith(prefix) } && head == null) return useGet()
        val probe = spec.buildUpon().setHttpMethod(DataSpec.HTTP_METHOD_HEAD)
            .setPosition(0).setLength(C.LENGTH_UNSET.toLong()).build()
        val result = try {
            direct(probe)
            mediaVersion(url, upstream.responseHeaders, 0)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            // Some CDNs only support GET. A rejected HEAD never authorizes a cache hit.
            if (e.responseCode !in setOf(403, 405, 501)) throw e
            null
        } finally { closeUpstream() }
        // Never index old prefix bytes under a newer version learned from a later HEAD.
        if (head != null && result != null && !result.matches(expected)) throw ResumeRejected()
        if (result != null) return result
        // An ordinary GET may provide a reliable tag when HEAD did not. Never pass
        // an unvalidated memory prefix off as a fresh GET in that case.
        return if (head == null) useGet() else null
    }

    private fun direct(spec: DataSpec): Long {
        opened = true
        return upstream.open(spec)
    }

    private fun IOException.isStorageError() = this is Cache.CacheException ||
        this is FileDataSource.FileDataSourceException

    private fun bypass(spec: DataSpec): Long {
        closeCurrent()
        if (!sameOwner()) throw IOException("Playback account changed")
        return direct(spec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!sameOwner()) throw IOException("Playback account changed")
        val spec = requireNotNull(request)
        if (length == 0) return 0
        if (spec.length != C.LENGTH_UNSET.toLong() && consumed >= spec.length) return C.RESULT_END_OF_INPUT
        if (current !== upstream && !active()) bypass(spec.subrange(consumed))
        val n = try {
            current.read(buffer, offset, length)
        } catch (failure: IOException) {
            if (current === upstream || !failure.isStorageError()) throw failure
            bypass(spec.subrange(consumed))
            upstream.read(buffer, offset, length)
        }
        if (!sameOwner()) throw IOException("Playback account changed")
        if (n > 0) consumed += n
        return n
    }

    private fun closeUpstream() {
        if (opened) {
            opened = false
            upstream.close()
        }
    }

    private fun closeCurrent() {
        try {
            if (current !== upstream) current.close()
        } catch (failure: IOException) {
            if (!failure.isStorageError()) throw failure
        } finally {
            current = upstream
            closeUpstream()
        }
    }

    override fun close() {
        request = null
        closeCurrent()
    }
}
