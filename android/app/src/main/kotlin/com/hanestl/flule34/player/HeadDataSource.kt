package com.hanestl.flule34.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource

// Serve the first bytes immediately, before waiting for the network. Transfer listeners
// stay on the upstream source so the bandwidth estimator sees real network traffic only.
@androidx.annotation.OptIn(UnstableApi::class)
internal class HeadDataSource(
    private val upstream: DataSource, private val url: String, private val head: MediaHead,
    private val valid: () -> Boolean = { true },
) : DataSource by upstream {
    private var memory: DataSpec? = null
    private var offset = 0
    private var left = 0L
    private var connected = false

    override fun open(dataSpec: DataSpec): Long {
        // ProgressiveMediaPeriod can add ICY metadata negotiation even for MP4. It must
        // not make all ordinary playback miss the prefix. Never override other conditions.
        val compatible = dataSpec.httpRequestHeaders.all { (name, value) ->
            (name.equals("Icy-MetaData", true) && value == "1") ||
                (name.equals("If-Match", true) && head.validator == ("ETag" to value))
        }
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || dataSpec.uri.toString() != url) {
            connected = true
            return upstream.open(dataSpec)
        }
        if (!valid()) throw ResumeRejected()
        // MP4 extractors may seek straight to the index, or reopen after a short read.
        // Even a new DataSource instance must validate against this selection’s prefix.
        if (dataSpec.position >= head.bytes.size || !compatible) return openTail(dataSpec, compatible)
        memory = dataSpec
        offset = dataSpec.position.toInt()
        val available = head.total - dataSpec.position
        left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) available else minOf(dataSpec.length, available)
        return if (dataSpec.length == C.LENGTH_UNSET.toLong()) left else dataSpec.length
    }

    private fun openTail(spec: DataSpec, compatible: Boolean): Long {
        val validator = head.validator ?: throw ResumeRejected()
        val remaining = head.total - spec.position
        val count = if (spec.length == C.LENGTH_UNSET.toLong()) remaining else minOf(spec.length, remaining)
        if (count <= 0L) throw ResumeRejected()
        val tail = if (compatible) spec.withAdditionalHeaders(mapOf("If-Range" to validator.second)) else spec
        connected = true
        val opened = upstream.open(tail)
        if ((upstream is HttpDataSource && upstream.responseCode != 206) ||
            !head.validates(upstream.responseHeaders, spec.position, count)) throw ResumeRejected()
        return opened
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!valid()) throw ResumeRejected()
        if (length == 0) return 0
        val spec = memory ?: return upstream.read(buffer, offset, length)
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val count = minOf(left, length.toLong(), (head.bytes.size - this.offset).toLong()).toInt()
        if (count > 0) {
            head.bytes.copyInto(buffer, offset, this.offset, this.offset + count)
            this.offset += count
            left -= count
            return count
        }
        openTail(spec.subrange(this.offset - spec.position, left), compatible = true)
        memory = null
        return upstream.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = memory?.uri ?: upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = when {
        memory == null -> upstream.responseHeaders
        head.validator == null -> emptyMap()
        else -> mapOf(head.validator.first to listOf(head.validator.second))
    }

    override fun close() {
        memory = null
        if (connected) {
            connected = false
            upstream.close()
        }
    }
}
