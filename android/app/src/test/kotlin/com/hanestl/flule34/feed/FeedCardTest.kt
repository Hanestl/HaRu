package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedCardTest {
    @Test fun cardThumbnailUpgradesOnlyNumericRulePathsAndPreservesSignedSuffix() {
        val base = "https://images.example.invalid/a%20b/123/"
        val suffix = "?key=a%2Fb&src=/100x80/7.jpg#cover"
        val original = base + "640x360/12.webp" + suffix
        assertEquals(base + "preview.jpg" + suffix, cardThumbnail(Site.R34, original))
        assertEquals(original, cardThumbnail(Site.HANIME, original))
    }

    @Test fun cardThumbnailLeavesUnrelatedOrInvalidSourcesAlone() {
        val base = "https://images.example.invalid/a/"
        for (source in listOf("", "file:///320x180/1.jpg", "data:image/png;base64,AA==",
            base + "preview.jpg", base + "320x180/cover.jpg", base + "320x180/2.jpg/extra",
            base + "image?ref=/320x180/2.jpg", base + "bad path/320x180/1.jpg")) {
            assertEquals(source, cardThumbnail(Site.R34, source))
        }
    }

    @Test fun numericCountsMatchFlutterCardPrecision() {
        assertEquals("999", compactCount("999"))
        assertEquals("1K", compactCount("1,000"))
        assertEquals("1.2K", compactCount("1200"))
        assertEquals("13K", compactCount("12750"))
        assertEquals("1.5M", compactCount("1,500,000"))
        assertEquals("12M", compactCount("12000000"))
    }

    @Test fun preservesAlreadyFormattedSiteLabels() {
        listOf("", "12.7K", "1.2万", "15 views").forEach { assertEquals(it, compactCount(it)) }
    }
}
