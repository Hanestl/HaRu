package com.hanestl.flule34.player

import com.hanestl.flule34.Stream
import org.junit.Assert.*
import org.junit.Test

class PlaybackRulesTest {
    private val hd = Stream("hd", "1080p")
    private val mid = Stream("mid", "720p")
    private val low = Stream("low", "360p")
    private val streams = listOf(hd, low, mid)

    @Test fun queueStartsAtZeroWithoutReadingHistoryInEitherRepeatMode() {
        for (repeat in listOf(false, true)) {
            assertEquals(0L, initialPlaybackPosition(repeat, true) { error("Unexpected queue history read") })
        }
    }

    @Test fun queueReturnUsesSessionPositionEvenWithHistoryDisabled() {
        val returning = QueueReturn(17_500L, false)
        for (repeat in listOf(true, false)) {
            assertEquals(17_500L, initialPlaybackPosition(repeat, false, returning) { error("History disabled") })
        }
        assertEquals(42_000L, initialPlaybackPosition(null, true, returning) { 42_000L })
    }

    @Test fun standaloneVideoOnlyResumesWhenHistoryIsEnabled() {
        assertEquals(42_000L, initialPlaybackPosition(null, true) { 42_000L })
        assertEquals(0L, initialPlaybackPosition(null, false) { error("History disabled") })
    }

    @Test fun bufferedRangesSurviveEmptySamplesAndExtendOverlaps() {
        val first = mergeBufferedRanges(emptyList(), 0, 30_000)
        assertSame(first, mergeBufferedRanges(first, 12_000, 12_000))
        assertSame(first, mergeBufferedRanges(first, 12_000, -1))
        assertSame(first, mergeBufferedRanges(first, 10_000, 20_000))
        assertEquals(listOf(0L..45_000L), mergeBufferedRanges(first, 25_000, 45_000))
    }

    @Test fun bufferedRangesPreserveSeekGapsInBothDirections() {
        val first = mergeBufferedRanges(emptyList(), 30_000, 40_000)
        val forward = mergeBufferedRanges(first, 70_000, 90_000)
        val back = mergeBufferedRanges(forward, -1, 10_000)
        assertEquals(listOf(0L..10_000L, 30_000L..40_000L, 70_000L..90_000L), back)
        assertEquals(listOf(30_000L..40_000L), first)
    }

    @Test fun bufferedRangesJoinTouchingSpansOnlyWhenTheGapIsFilled() {
        val ranges = listOf(0L..10L, 20L..30L, 40L..50L, 80L..90L)
        assertEquals(listOf(0L..50L, 80L..90L), mergeBufferedRanges(ranges, 10, 40))
        assertEquals(listOf(0L..10L, 11L..50L, 80L..90L), mergeBufferedRanges(ranges, 11, 45))
    }

    @Test fun unknownFullscreenOrientationMatchesTheLandscapeSetting() {
        for (value in listOf(null, "", "obsolete", "landscape")) {
            assertTrue(useLandscapeFullscreen(value))
        }
        assertFalse(useLandscapeFullscreen("device"))
    }

    @Test fun invalidPlaybackQualityUsesDefaultBeforeNetworkPolicyAndStreamSelection() {
        val ultra = Stream("ultra", "2160p")
        for (value in listOf(null, "", "unknown", "4320p", "240p")) {
            assertEquals("1080p", preferredQuality(value, null, false))
            assertEquals("480p", preferredQuality(value, "automatic", true))
            assertEquals("1080p", preferredQuality(value, "alwaysDefault", true))
            assertSame(hd, chooseStream(streams + ultra, preferredQuality(value, "automatic", false)))
        }
        assertSame(ultra, chooseStream(streams + ultra, preferredQuality("auto", "automatic", false)))
    }

    @Test fun mobilePolicyCapsAutomaticQualityWithoutRaisingLowPreferences() {
        assertEquals("480p", preferredQuality("auto", "automatic", true))
        assertEquals("480p", preferredQuality("1080p", "automatic", true))
        assertEquals("360p", preferredQuality("360p", "automatic", true))
        assertEquals("1080p", preferredQuality("1080p", "automatic", false))
        assertEquals("2160p", preferredQuality("2160p", "alwaysDefault", true))
        assertEquals("360p", preferredQuality("1080p", "dataSaver", true))
        assertEquals("720p", preferredQuality("1080p", "dataSaver", false))
    }

    @Test fun unknownNetworkPoliciesMatchTheAutomaticSelectionShownInSettings() {
        for (policy in listOf("", "unsupported", "automatic")) {
            for (quality in listOf("auto", "2160p", "1080p", "720p", "480p", "360p")) {
                val mobile = if (quality == "360p") "360p" else "480p"
                assertEquals(mobile, preferredQuality(quality, policy, true))
                assertEquals(quality, preferredQuality(quality, policy, false))
                assertSame(low, chooseStream(streams, preferredQuality(quality, policy, true)))
            }
        }
        assertSame(hd, chooseStream(streams, preferredQuality("auto", "alwaysDefault", true)))
    }

    @Test fun refreshedQualityTracksTheMenuWithoutReplacingThePlayingSource() {
        val fresh = hd.copy(url = "hd?new", headers = mapOf("X-Test" to "new"))
        assertSame(fresh, selectedQualityStream(listOf(low, fresh), hd))
        assertNull(selectedQualityStream(listOf(low), hd))
        assertNull(selectedQualityStream(streams, null))
    }

    @Test fun sameQualityAlternativesPreferTheActualSourceThenItsUpdatedHeaders() {
        val alternate = hd.copy(url = "alternate")
        val updated = hd.copy(headers = mapOf("X-Test" to "new"))
        assertSame(hd, selectedQualityStream(listOf(alternate, updated, hd), hd))
        assertSame(updated, selectedQualityStream(listOf(alternate, updated), hd))
        assertSame(alternate, selectedQualityStream(listOf(alternate, hd.copy(url = "other")), hd))
    }

    @Test fun selectionUsesBestQualityBelowTargetThenSmallestAvailable() {
        assertSame(mid, chooseStream(streams, "720p"))
        assertSame(mid, chooseStream(streams, "960p"))
        assertSame(low, chooseStream(streams, "240p"))
        assertSame(hd, chooseStream(streams, "2160p (4K)"))
        assertSame(hd, chooseStream(streams, "auto"))
        assertNull(chooseStream(emptyList(), "720p"))
        val local = Stream("content://media/video/1", "MP4")
        assertSame(local, chooseStream(listOf(local), "1080p"))
    }

    @Test fun highestQualityIsIndependentOfServerOrder() {
        assertSame(hd, chooseStream(listOf(low, hd, mid), "auto"))
        assertSame(hd, chooseStream(listOf(Stream("playlist", "auto"), mid, hd), "auto"))
        val last = Stream("file", "MP4")
        assertSame(last, chooseStream(listOf(Stream("other", "SD"), last), "auto"))
    }

    @Test fun sourceRankingRecognizesLegacyLabelsAndFileNames() {
        val four = Stream("four", "4K")
        val eight = Stream("eight", "8k UHD")
        val full = Stream("full", "1920×1080")
        val url = Stream("https://example.invalid/movie_720p.mp4?token=abc", "MP4")
        val sources = listOf(four, full, url, eight, low)
        assertSame(eight, chooseStream(sources, "auto"))
        assertSame(four, chooseStream(sources, "2160p"))
        assertSame(full, chooseStream(sources, "1080p"))
        assertSame(url, chooseStream(sources, "960p"))
        assertSame(full, recoveryStream(sources, four, setOf(four.url)))
    }

    @Test fun recoverySkipsFailedUrlsAndPrefersFreshSameQuality() {
        val refreshed = Stream("refreshed", "1080p")
        assertSame(refreshed, recoveryStream(streams + refreshed, hd, setOf(hd.url)))
        assertSame(mid, recoveryStream(streams, hd, setOf(hd.url)))
        assertSame(low, recoveryStream(streams, hd, setOf(hd.url, mid.url)))
        assertNull(recoveryStream(streams, hd, streams.map { it.url }.toSet()))
        assertNull(recoveryStream(listOf(Stream("", "1080p")), hd, emptySet()))
    }

    @Test fun temporaryBoostRestoresOriginalRateOnlyOnceAcrossCleanupPaths() {
        var rate = 1.25f
        val writes = mutableListOf<Float>()
        val boost = TemporarySpeedBoost({ rate }) { rate = it; writes.add(it) }
        assertTrue(boost.start())
        assertFalse(boost.start())
        assertTrue(boost.active)
        assertEquals(2f, rate, 0f)
        boost.stop()
        boost.stop()
        assertFalse(boost.active)
        assertEquals(listOf(2f, 1.25f), writes)
    }

    @Test fun temporaryBoostDoesNotOverwriteANewPlaybackRate() {
        var rate = .5f
        val boost = TemporarySpeedBoost({ rate }) { rate = it }
        assertTrue(boost.start())
        rate = 1.5f
        boost.stop()
        assertEquals(1.5f, rate, 0f)
        assertTrue(boost.start())
        boost.stop()
        assertEquals(1.5f, rate, 0f)
    }

    @Test fun temporaryBoostClearsStateWhenThePlayerRejectsSpeedChanges() {
        var rate = 1f
        var fail = true
        val boost = TemporarySpeedBoost({ rate }) {
            rate = it
            if (fail) throw IllegalStateException("Offline player")
        }
        assertFalse(boost.start())
        assertFalse(boost.active)
        assertEquals(1f, rate, 0f)
        fail = false
        assertTrue(boost.start())
        fail = true
        boost.stop()
        assertFalse(boost.active)
    }

    @Test fun playerDragIncludesMotionBeforeRecognitionAndLocksTheFirstAxis() {
        val drag = PlayerDrag(120f, 80f, 14f)
        drag.update(132f, 80f)
        assertNull(drag.axis)
        drag.update(134f, 80f)
        assertEquals(Axis.Seek, drag.axis)
        assertEquals(14_000L, dragPosition(0L, 100_000L, drag.dx, 100))
        drag.update(110f, 145f)
        assertEquals(Axis.Seek, drag.axis)
        assertEquals(40_000L, dragPosition(50_000L, 100_000L, drag.dx, 100))
    }

    @Test fun playerDragUsesTheOriginalTouchForVolumeAndResetsBetweenGestures() {
        val drag = PlayerDrag(300f, 90f, 14f)
        drag.update(298f, 65f)
        assertEquals(Axis.Volume, drag.axis)
        assertEquals(.75f, dragVolume(.5f, drag.dy, 100), .0001f)
        drag.update(380f, 90f)
        assertEquals(Axis.Volume, drag.axis)
        assertEquals(.5f, dragVolume(.5f, drag.dy, 100), .0001f)
        val next = PlayerDrag(380f, 90f, 14f)
        next.update(360f, 90f)
        assertEquals(Axis.Seek, next.axis)
    }

    @Test fun axisUsesThresholdAndDominantDirection() {
        assertNull(dragAxis(6f, 6f, 14f))
        assertEquals(Axis.Seek, dragAxis(-30f, 8f, 14f))
        assertEquals(Axis.Volume, dragAxis(8f, -30f, 14f))
        assertEquals(Axis.Seek, dragAxis(-20f, -20f, 14f))
    }

    @Test fun seekSpansAtMostTenMinutesAndClampsToTimeline() {
        assertEquals(480_000L, dragPosition(180_000, 1_800_000, 50f, 100))
        assertEquals(30_000L, dragPosition(0, 60_000, 50f, 100))
        assertEquals(0L, dragPosition(1_000, 60_000, -10f, 100))
        assertEquals(60_000L, dragPosition(55_000, 60_000, 100f, 100))
        assertEquals(5_000L, dragPosition(5_000, 0, 80f, 100))
        assertEquals(5_000L, dragPosition(5_000, 60_000, 80f, 0))
    }

    @Test fun volumeIsNormalizedAndClamped() {
        assertEquals(0.9f, dragVolume(0.4f, -50f, 100), 0.0001f)
        assertEquals(1f, dragVolume(0.8f, -100f, 100), 0.0001f)
        assertEquals(0f, dragVolume(0.1f, 50f, 100), 0.0001f)
        assertEquals(0.3f, dragVolume(0.3f, 50f, 0), 0.0001f)
    }

    @Test fun timeFormattingHandlesUnknownDurationAndHours() {
        assertEquals("00:00", clock(Long.MIN_VALUE))
        assertEquals("01:05", clock(65_777))
        assertEquals("1:01:01", clock(3_661_000))
    }
}
