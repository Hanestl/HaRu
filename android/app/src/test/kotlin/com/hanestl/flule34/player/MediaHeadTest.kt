package com.hanestl.flule34.player

import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MediaHeadTest {
    @get:Rule val server = MockWebServer()
    private val client = OkHttpClient()
    private val stream by lazy { Stream(server.url("/clip.mp4?token=example").toString(), "720p",
        mapOf("Referer" to "https://example.invalid/")) }
    private val mp4 = "0000ftypisom"
    private fun part() = MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4")
        .setHeader("Content-Range", "bytes 0-11/40").setBody(mp4)

    @Test fun boundedRangeAndVersionedContinuation() = runBlocking {
        server.enqueue(part().setHeader("ETag", "\"v1\""))
        val head = requireNotNull(readMediaHead(client, stream, mp4.length))
        val request = server.takeRequest()
        assertEquals("bytes=0-11", request.getHeader("Range"))
        assertEquals("identity", request.getHeader("Accept-Encoding"))
        assertEquals("https://example.invalid/", request.getHeader("Referer"))
        assertEquals(40L, head.total)
        assertArrayEquals(mp4.toByteArray(), head.bytes)
        val tail = mapOf("ETag" to listOf("\"v1\""), "content-range" to listOf("bytes 12-39/40"))
        assertTrue(head.validates(tail))
        assertFalse(head.validates(tail + ("ETag" to listOf("\"v2\""))))
        assertFalse(head.validates(tail + ("content-range" to listOf("bytes 13-39/40"))))
        assertFalse(head.validates(tail + ("content-range" to listOf("bytes 12-44/45"))))
        assertFalse(head.validates(emptyMap()))
    }

    @Test fun malformedAndUnversionedResponsesAreNotReusable() = runBlocking {
        for (response in listOf(part(), part().setHeader("ETag", "W/\"weak\""),
                part().setHeader("Content-Range", "bytes 0-19/40"),
                MockResponse().setBody(mp4 + "too long"), MockResponse().setBody("<html>"),
                MockResponse().setResponseCode(403).setBody("denied"))) {
            server.enqueue(response)
            assertNull(readMediaHead(client, stream, mp4.length))
        }
        assertNull(readMediaHead(client, stream.copy(url = server.url("/index.m3u8").toString()), 12))
        assertNull(readMediaHead(client, stream.copy(url = "/storage/video.mp4"), 12))
        assertEquals(6, server.requestCount)
    }

    @Test fun exactMatchRequiresAccountSiteStreamAndFreshness() = runBlocking {
        server.enqueue(MockResponse().setBody(mp4))
        val head = requireNotNull(readMediaHead(client, stream, 24))
        val video = Video(Site.R34, "42", "title", "")
        val candidate = NextHead("42", "owner", stream, head, 10L)
        assertSame(head, candidate.match(video, "owner", stream, 20L))
        assertNull(candidate.match(video.copy(site = Site.HANIME), "owner", stream, 20L))
        assertNull(candidate.match(video, null, stream, 20L))
        assertNull(candidate.match(video, "owner", stream.copy(headers = emptyMap()), 20L))
        assertNull(candidate.match(video, "owner", stream.copy(url = "https://example.invalid/other.mp4"), 20L))
        assertNull(candidate.match(video, "owner", stream, 121_000_000_000L))
    }

    @Test fun cancellingAnInFlightReadCancelsTheHttpCall() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val started = CompletableDeferred<Call>()
        val factory = object : Call.Factory {
            override fun newCall(request: okhttp3.Request): Call =
                client.newCall(request).also { started.complete(it) }
        }
        val worker = launch { readMediaHead(factory, stream, 12) }
        val call = withTimeout(3000) { started.await() }
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        worker.cancelAndJoin()
        assertTrue(call.isCanceled())
    }

    @Test fun playbackHasPriorityOverSpeculation() = runTest {
        assertFalse(canWarmHead(false, 20_000, 30_000, 30_000))
        assertFalse(canWarmHead(true, 0, 220_000, 35_000))
        assertFalse(canWarmHead(true, 4_000, 50_000, 7_000))
        assertTrue(canWarmHead(true, 4_000, 50_000, 16_000))
        assertTrue(canWarmHead(true, 12_000, 15_000, 15_000))
        assertTrue(headLimit(true) < headLimit(false))
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var ready = false
        val result = async { whileBuffered<Unit>({ ready }) {
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        } }
        delay(500)
        assertFalse(started.isCompleted)
        ready = true
        started.await()
        ready = false
        assertNull(result.await())
        assertTrue(cancelled.isCompleted)
    }
}
