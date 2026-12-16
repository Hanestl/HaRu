package com.hanestl.flule34.downloads

import com.hanestl.flule34.Stream
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadTransferTest {
    @get:Rule val temp = TemporaryFolder()
    @get:Rule val server = MockWebServer()
    private val file by lazy { temp.newFile("media.part") }
    private val validator by lazy { temp.newFile("media.validator") }
    private val transfer by lazy { DownloadTransfer(OkHttpClient(), file, validator) }
    private val progress = mutableListOf<Pair<Long, Long>>()

    private fun fetch(path: String = "/media.mp4") = runBlocking {
        val source = Stream(server.url(path).toString(), "720p", mapOf("Referer" to "https://example.invalid/"))
        transfer.run(source, { bytes, total -> progress += bytes to total }, {})
    }

    private fun seed() {
        file.writeText("abc")
        validator.writeText("\"v1\"")
    }

    private fun ranged(tag: String) = MockResponse().setResponseCode(206)
        .setHeader("Content-Range", "bytes 3-5/6").setHeader("ETag", tag).setBody("def")

    @Test fun resumesOnlyTheMissingRange() {
        seed()
        server.enqueue(ranged(validator.readText()))
        fetch()
        val request = server.takeRequest()
        assertEquals("bytes=3-", request.getHeader("Range"))
        assertEquals(validator.readText(), request.getHeader("If-Range"))
        assertEquals("identity", request.getHeader("Accept-Encoding"))
        assertEquals("https://example.invalid/", request.getHeader("Referer"))
        assertEquals("abcdef", file.readText())
        assertEquals(3L to 6L, progress.first())
        assertEquals(6L to 6L, progress.last())
    }

    @Test fun boundedResumeRequestsTheNextOffsetWithoutPublishingTheSegment() {
        seed()
        server.enqueue(ranged(validator.readText()).setHeader("Content-Range", "bytes 3-5/9")
            .setChunkedBody("def", 2))
        server.enqueue(ranged(validator.readText()).setHeader("Content-Range", "bytes 6-8/9").setBody("ghi"))
        fetch()
        assertEquals(2, server.requestCount)
        assertEquals("bytes=3-", server.takeRequest().getHeader("Range"))
        val next = server.takeRequest()
        assertEquals("bytes=6-", next.getHeader("Range"))
        assertEquals(validator.readText(), next.getHeader("If-Range"))
        assertEquals("abcdefghi", file.readText())
        assertTrue(progress.contains(6L to 9L))
        assertTrue(progress.all { it.second == 9L })
        assertEquals(9L to 9L, progress.last())
    }

    @Test fun boundedResumeRejectsShortOrExcessChunkedBodies() {
        seed()
        for (body in listOf("de", "defghi")) {
            server.enqueue(ranged(validator.readText()).setHeader("Content-Range", "bytes 3-5/9")
                .setChunkedBody(body, 2))
            assertThrows(IOException::class.java) { fetch() }
            assertEquals("abc", file.readText())
            assertTrue(progress.none { (bytes, total) -> bytes >= total })
        }
    }

    @Test fun changedTotalBetweenSegmentsRequiresCleanRestart() {
        seed()
        server.enqueue(ranged(validator.readText()).setHeader("Content-Range", "bytes 3-5/9"))
        server.enqueue(ranged(validator.readText()).setHeader("Content-Range", "bytes 6-7/8").setBody("gh"))
        assertThrows(IOException::class.java) { fetch() }
        assertFalse(file.exists())
        assertFalse(validator.exists())
        assertTrue(progress.none { (bytes, total) -> bytes >= total })
    }

    @Test fun ignoredRangeReplacesOldBytes() {
        seed()
        server.enqueue(MockResponse().setBody("replaced"))
        fetch()
        assertEquals("replaced", file.readText())
        assertEquals("", validator.readText())
    }

    @Test fun disconnectResumesFromPersistedBytesAfterUrlRefresh() {
        val media = "0123456789abcdef".repeat(8192)
        server.enqueue(MockResponse().setHeader("ETag", "\"v1\"").setBody(media)
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertThrows(IOException::class.java) { fetch() }
        assertNull(server.takeRequest().getHeader("Range"))
        val offset = file.length().toInt()
        assertTrue(offset in 1 until media.length)
        assertEquals(media.take(offset), file.readText())
        assertEquals("\"v1\"", validator.readText())
        assertTrue(progress.none { (bytes, total) -> bytes == total })

        server.enqueue(MockResponse().setResponseCode(206).setHeader("ETag", "\"v1\"")
            .setHeader("Content-Range", "bytes $offset-${media.lastIndex}/${media.length}")
            .setBody(media.drop(offset)))
        fetch("/media.mp4?refreshed")
        val request = server.takeRequest()
        assertEquals("/media.mp4?refreshed", request.path)
        assertEquals("bytes=$offset-", request.getHeader("Range"))
        assertEquals("\"v1\"", request.getHeader("If-Range"))
        assertEquals(media, file.readText())
        assertEquals(media.length.toLong() to media.length.toLong(), progress.last())
    }

    @Test fun invalidSidecarsNeverBecomeRequestHeaders() {
        for (invalid in listOf("", "W/\"v1\"", "not a date", "\"v1\"\ninvalid")) {
            seed()
            validator.writeText(invalid)
            server.enqueue(MockResponse().setHeader("ETag", "W/\"v2\"").setBody("new"))
            fetch()
            val request = server.takeRequest()
            assertNull(request.getHeader("Range"))
            assertNull(request.getHeader("If-Range"))
            assertEquals("new", file.readText())
            assertEquals("", validator.readText())
        }
    }

    @Test fun weakEtagFallsBackToLastModified() {
        val date = "Wed, 21 Oct 2015 07:28:00 GMT"
        server.enqueue(MockResponse().setHeader("ETag", "W/\"v1\"")
            .setHeader("Last-Modified", date).setBody("abc"))
        fetch()
        server.takeRequest()
        assertEquals(date, validator.readText())
        server.enqueue(ranged("W/\"v1\"").setHeader("Last-Modified", date))
        fetch()
        assertEquals(date, server.takeRequest().getHeader("If-Range"))
        assertEquals("abcdef", file.readText())
    }

    @Test fun invalidRangeNeverOverwritesPartial() {
        seed()
        for (response in listOf(
            ranged("\"v1\"").setHeader("Content-Range", "bytes 2-5/6"),
            ranged("\"v1\"").setBody("de"),
            ranged("\"v1\"").setChunkedBody("defextra", 3),
        )) {
            server.enqueue(response)
            assertThrows(IOException::class.java) { fetch() }
            assertEquals("abc", file.readText())
            assertEquals("\"v1\"", validator.readText())
            assertTrue(progress.none { (bytes, total) -> bytes >= total })
        }
        server.enqueue(ranged("\"v1\"").setChunkedBody("def", 2))
        fetch()
        assertEquals("abcdef", file.readText())
    }

    @Test fun changedMediaOrInvalidRangeRequiresCleanRestart() {
        for (response in listOf(
            ranged("\"v2\""),
            ranged("W/\"v1\""),
            ranged("\"v1\"").removeHeader("ETag"),
            MockResponse().setResponseCode(416).setHeader("Content-Range", "bytes */3"),
        )) {
            seed()
            server.enqueue(response)
            assertThrows(IOException::class.java) { fetch() }
            server.takeRequest()
            assertFalse(validator.exists())
            assertFalse(file.exists())
            server.enqueue(MockResponse().setBody("new"))
            fetch()
            assertNull(server.takeRequest().getHeader("Range"))
            assertEquals("new", file.readText())
        }
    }

    @Test fun containerFollowsBytesEvenOnOpaqueEndpointsAndAfterRestart() {
        val mp4 = byteArrayOf(0, 0, 0, 20) + "ftypxxxx0000mp42".toByteArray()
        val webm = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0x87.toByte(),
            0x42, 0x82.toByte(), 0x84.toByte()) + "webm".toByteArray()
        for ((media, payload) in listOf(DownloadMedia.MP4 to mp4, DownloadMedia.WEBM to webm)) {
            server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream")
                .setBody(okio.Buffer().write(payload)))
            fetch("/opaque?signature=1")
            assertEquals(media, DownloadMedia.detect(file))
        }
        file.writeBytes(byteArrayOf(0, 0, 0, 16) + "ftypavif0000".toByteArray())
        assertNull(DownloadMedia.detect(file))
        file.writeBytes(webm.copyOf(8) + "matroska".toByteArray())
        assertNull(DownloadMedia.detect(file))
    }

    @Test fun expiredUrlsAndMislabeledErrorPagesDoNotCorruptPartial() {
        seed()
        server.enqueue(MockResponse().setResponseCode(403))
        assertThrows(IOException::class.java) { fetch() }
        for (content in listOf("  <!DOCTYPE html><html>login", "<html>error", "#EXTM3U", "  <MPD>", "{\"error\":404}")) {
            server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream").setBody(content))
            assertThrows(MissingSource::class.java) { fetch() }
            assertEquals("abc", file.readText())
        }
    }
}
