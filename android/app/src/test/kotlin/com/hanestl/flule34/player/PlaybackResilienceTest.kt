package com.hanestl.flule34.player

import com.hanestl.flule34.Detail
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.VerificationRequired
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class PlaybackResilienceTest {
    @Test fun refreshErrorsRemainActionableAcrossWrappers() {
        val failures = listOf(
            VerificationRequired("https://example.invalid/") to LoadIssue.VERIFY,
            HttpFailure(429) to LoadIssue.RATE_LIMIT,
            HttpFailure(403) to LoadIssue.GENERIC,
            SocketTimeoutException() to LoadIssue.TIMEOUT,
            UnknownHostException() to LoadIssue.UNREACHABLE,
            SSLException("test") to LoadIssue.SECURE,
        )
        for ((cause, expected) in failures) assertEquals(expected, IOException(cause).playbackIssue())
    }

    @Test fun aRefreshCanChangeMetadataButCannotChangeThePlaybackIdentity() {
        val stream = Stream("https://example.invalid/clip.mp4?sig=a", "720p", mapOf("X-Test" to "one"))
        val video = Video(Site.R34, "1", "title", "https://example.invalid/1")
        val detail = Detail(video, listOf(stream))
        assertTrue(detail.samePlaybackAs(detail.copy(video = video.copy(title = "new title"), description = "new")))
        assertFalse(detail.samePlaybackAs(detail.copy(video = video.copy(site = Site.HANIME))))
        assertFalse(detail.samePlaybackAs(detail.copy(video = video.copy(id = "2"))))
        assertFalse(detail.samePlaybackAs(detail.copy(video = video.copy(url = "https://example.invalid/other"))))
        for (changed in listOf(stream.copy(url = stream.url + "b"), stream.copy(quality = "480p"),
            stream.copy(headers = mapOf("X-Test" to "two")))) {
            assertFalse(detail.samePlaybackAs(detail.copy(streams = listOf(changed))))
        }
    }

    @Test fun seekChecksTheRequestedSpanNotJustTheStartOfTheTail() {
        val head = MediaHead(ByteArray(8), 20L, "ETag" to "\"v1\"")
        val headers = mapOf("ETag" to listOf("\"v1\""), "Content-Range" to listOf("bytes 14-17/20"))
        assertTrue(head.validates(headers, 14L, 4L))
        assertFalse(head.validates(headers, 13L, 4L))
        assertFalse(head.validates(headers, 14L, 6L))
        assertFalse(head.validates(headers + ("Content-Length" to listOf("3")), 14L, 4L))
        assertFalse(head.validates(headers + ("Content-Encoding" to listOf("gzip")), 14L, 4L))
        assertFalse(head.validates(headers + ("ETag" to listOf("\"v2\"")), 14L, 4L))
    }

    @Test fun volumeReportsDiscreteStepsWithoutRepeatedSystemCalls() {
        val calls = mutableListOf<Int>()
        val drag = VolumeDrag(5, 10)
        fun move(dy: Int) = drag.adjust(dy.toFloat(), 100) { calls += it }
        assertEquals(50, move(-4))
        assertTrue(calls.isEmpty())
        for (dy in -6 downTo -14) assertEquals(60, move(dy))
        assertEquals(100, move(-120))
        assertEquals(100, move(-160))
        assertEquals(0, move(120))
        assertEquals(listOf(6, 10, 0), calls)
    }
}
