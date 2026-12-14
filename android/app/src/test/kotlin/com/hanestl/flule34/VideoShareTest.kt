package com.hanestl.flule34

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoShareTest {
    @Test fun ruleShareUsesOnlyTheMatchingPublicPath() {
        val video = Video(Site.R34, "42", "Offline", "/video/42/sample%20title/?ref=test#part")
        assertEquals("Offline\n${Site.R34.base}/video/42/sample%20title/", video.shareText())
        assertEquals(video.shareText(), video.copy(url = "").shareText(video.url))
    }

    @Test fun hanimeShareRebuildsWatchLinkWithoutExtraParameters() {
        val video = Video(Site.HANIME, "17", "Sample", "/watch?v=99&source=feed#time")
        assertEquals("Sample\n${Site.HANIME.base}/watch?v=17", video.shareText())
    }

    @Test fun malformedSlugUsesCleanFallbackWithoutForwardingEncodedDelimiters() {
        for (part in listOf("x%3Fkey=test", "x%23private", "a%5Cb", "a%0Ab", "a%00b")) {
            val video = Video(Site.R34, "42", "Offline", "/video/42/$part/")
            assertEquals("Offline\n${Site.R34.base}/video/42/clean/", video.shareText("/video/42/clean/?ref=test"))
        }
    }

    @Test fun localAndUnrelatedSourcesAreNeverForwarded() {
        val video = Video(Site.R34, "42", "", "")
        for (url in listOf("file:///private/test.mp4", "content://local/test", "/video/99/wrong/",
            "https://example.invalid/video/42/private/", "/streams/video.mp4?signature=sample", "/video/42/a%2Fb/")) {
            assertEquals("${Site.R34.base}/video/42/", video.copy(url = url).shareText())
        }
        assertEquals("Offline", video.copy(id = "local:17", title = "Offline").shareText())
    }
}
