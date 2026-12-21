package com.hanestl.flule34.player

import com.hanestl.flule34.Site
import org.junit.Assert.*
import org.junit.Test

class PlaybackCachePolicyTest {
    @Test fun extensionlessEndpointsAreLimitedToTheirFirstParty() {
        assertTrue(cacheablePlaybackUrl(Site.R34, "https://rule34video.com/media/clip?x=2"))
        assertTrue(cacheablePlaybackUrl(Site.R34, "https://cdn.rule34video.com/media/clip/"))
        assertFalse(cacheablePlaybackUrl(Site.HANIME, "https://rule34video.com/media/clip"))
        assertFalse(cacheablePlaybackUrl(Site.R34, "https://evilrule34video.com/media/clip"))
        assertFalse(cacheablePlaybackUrl(Site.R34, "https://rule34video.com/media/clip.m3u8"))
        assertFalse(cacheablePlaybackUrl(Site.R34, "https://rule34video.com/media/clip.mpd"))
        assertFalse(cacheablePlaybackUrl(Site.R34, "http://rule34video.com/media/clip.mp4"))
    }

    @Test fun defaultAndBoundedChoices() {
        assertEquals(2_147_483_648L, playbackCacheBytes(null))
        assertEquals(2_147_483_648L, playbackCacheBytes("-1"))
        assertEquals(2_147_483_648L, playbackCacheBytes("99999999999999999"))
        for (limit in listOf(0, 512, 1024, 2048, 5120, 10240)) {
            assertEquals(limit.toLong() * 1024L * 1024L, playbackCacheBytes(limit.toString()))
        }
    }

    private fun key(url: String = "https://example.invalid/a.mp4?token=first",
                    headers: Map<String, List<String>> = emptyMap(), position: Long = 0) =
        mediaVersion(url, mapOf("Content-Type" to listOf("video/mp4"), "Content-Length" to listOf("100"),
            "ETag" to listOf("\"v1\"")) + headers, position)?.key("R34.guest.")

    @Test fun onlyStrongMatchingMediaAllowsQueryRenewal() {
        val first = requireNotNull(key())
        assertFalse(first.contains("example.invalid"))
        assertFalse(first.contains("first"))
        assertFalse(first.contains("v1"))
        assertEquals(first, key("https://example.invalid/a.mp4?token=second"))
        assertNotEquals(first, key("https://example.invalid/b.mp4?token=first"))
        assertNotEquals(first, key(headers = mapOf("ETag" to listOf("\"v2\""))))
        val date = mapOf("ETag" to listOf("W/\"weak\""), "Last-Modified" to listOf("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertNotEquals(requireNotNull(key(headers = date)), key("https://example.invalid/a.mp4?token=second", date))
    }

    @Test fun rejectUntrustedOrProhibitedStorageAndInconsistentRanges() {
        for (field in listOf("Content-Type" to "text/html", "Content-Length" to "0", "ETag" to "W/\"weak\"",
            "Cache-Control" to "private, no-store", "Content-Encoding" to "gzip", "Content-Range" to "bytes 1-100/101")) {
            assertNull(key(headers = mapOf(field.first to listOf(field.second))))
        }
        assertNull(key(headers = mapOf("Cache-Control" to listOf("private", "no-store"))))
        val continuation = mapOf("Content-Length" to listOf("40"), "Content-Range" to listOf("bytes 60-99/100"))
        assertEquals(key(), key(headers = continuation, position = 60))
        assertNull(key(headers = continuation, position = 61))
    }
}
