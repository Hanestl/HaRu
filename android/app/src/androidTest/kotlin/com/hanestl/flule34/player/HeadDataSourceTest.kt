package com.hanestl.flule34.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class HeadDataSourceTest {
    private val url = "https://example.invalid/movie.mp4"
    private val spec = DataSpec(Uri.parse(url))
    private val head = MediaHead("abcdefgh".toByteArray(), 12, "ETag" to "\"v1\"")
    private class Tail : DataSource {
        var request: DataSpec? = null
        var closed = false
        var tag = "\"v1\""
        private var remaining = 4
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun getUri() = request?.uri
        override fun getResponseHeaders() = mapOf("etag" to listOf(tag), "Content-Range" to listOf("bytes 8-11/12"))
        override fun open(dataSpec: DataSpec): Long { request = dataSpec; return 4 }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining == 0) return C.RESULT_END_OF_INPUT
            val n = minOf(remaining, length)
            "ijkl".toByteArray().copyInto(buffer, offset, 4 - remaining, 4 - remaining + n)
            remaining -= n
            return n
        }
        override fun close() { closed = true }
    }

    @Test fun hitSuppliesFirstReadWithoutNetworkAndRequestsOnlyMissingTail() {
        val network = Tail()
        val source = HeadDataSource(network, url, head)
        val output = ByteArray(12)
        assertEquals(12L, source.open(spec.withAdditionalHeaders(mapOf("Icy-MetaData" to "1"))))
        assertEquals(listOf("\"v1\""), source.responseHeaders["ETag"])
        assertEquals(8, source.read(output, 0, 12))
        assertNull(network.request)
        assertEquals(4, source.read(output, 8, 4))
        assertEquals("abcdefghijkl", String(output))
        val tail = requireNotNull(network.request)
        assertEquals(8L, tail.position)
        assertEquals(4L, tail.length)
        assertEquals("\"v1\"", tail.httpRequestHeaders["If-Range"])
        source.close()
        assertTrue(network.closed)
    }

    @Test fun seekInsideCachedBytesAvoidsNetworkAndDifferentUrlBypassesCache() {
        val network = Tail()
        val source = HeadDataSource(network, url, head)
        assertEquals(3L, source.open(spec.subrange(2, 3)))
        val output = ByteArray(4)
        assertEquals(3, source.read(output, 1, 3))
        assertEquals("cde", String(output, 1, 3))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(output, 0, 1))
        source.close()
        assertNull(network.request)
        source.open(DataSpec(Uri.parse("$url?changed=1")))
        assertNotNull(network.request)
        source.close()
    }

    @Test fun rejectChangedTailBeforeExposingBytes() {
        val network = Tail().apply { tag = "\"v2\"" }
        val source = HeadDataSource(network, url, head)
        source.open(spec)
        assertEquals(8, source.read(ByteArray(8), 0, 8))
        try {
            source.read(ByteArray(4), 0, 4)
            fail("New object must not be appended to a stale prefix")
        } catch (_: IOException) { } finally { source.close() }
        assertTrue(network.closed)
    }
}
