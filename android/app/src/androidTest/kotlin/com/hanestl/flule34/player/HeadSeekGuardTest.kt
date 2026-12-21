package com.hanestl.flule34.player

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class HeadSeekGuardTest {
    private val url = "https://example.invalid/video.mp4"
    private val request = DataSpec(Uri.parse(url))
    private val prefix = MediaHead(ByteArray(8), 20L, "ETag" to "\"v1\"", allowDisk = false)

    private class Tail : DataSource {
        var tag = "\"v1\""
        var reads = 0
        var spec: DataSpec? = null
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun getUri() = spec?.uri
        override fun getResponseHeaders() = mapOf("ETag" to listOf(tag), "Content-Range" to listOf("bytes 14-17/20"))
        override fun open(dataSpec: DataSpec): Long { spec = dataSpec; return 4 }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int { reads++; return 1 }
        override fun close() = Unit
    }

    @Test fun reopeningPastPrefixRejectsChangedVersionEvenWithoutDiskCache() {
        val network = Tail()
        val source = HeadDataSource(network, url, prefix)
        source.open(request)
        assertEquals(8, source.read(ByteArray(8), 0, 8))
        source.close()
        assertNull(network.spec)
        val seek = request.subrange(14L, 4L)
        network.tag = "\"v2\""
        try {
            assertThrows(ResumeRejected::class.java) { source.open(seek) }
            assertEquals(0, network.reads)
        } finally { source.close() }
        network.tag = "\"v1\""
        try {
            assertEquals(4L, source.open(seek))
            assertEquals("\"v1\"", network.spec?.httpRequestHeaders?.get("If-Range"))
            assertEquals(1, source.read(ByteArray(1), 0, 1))
        } finally { source.close() }
    }

    @Test fun clearingOrChangingOwnerStopsAnAlreadyOpenMemoryRead() {
        var valid = true
        val network = Tail()
        val source = HeadDataSource(network, url, prefix) { valid }
        try {
            source.open(request)
            valid = false
            assertThrows(ResumeRejected::class.java) { source.read(ByteArray(8), 0, 8) }
            assertNull(network.spec)
        } finally { source.close() }
    }
}
