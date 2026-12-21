package com.hanestl.flule34

import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.VerificationRequired
import com.hanestl.flule34.storage.replacementCover
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class FolderChecksTest {
    private val clip = Video(Site.R34, "42", "test", "/video/42/demo/")
    private val newPhoto = clip.copy(thumbnail = "https://rule34video.com/media/42.jpg")

    @Test fun onlyTrustedDurableThumbnailForSameVideoCanReplaceOldCover() {
        assertEquals(newPhoto.thumbnail, clip.replacementCover(newPhoto))
        assertNull(clip.replacementCover(newPhoto.copy(id = "43")))
        assertNull(clip.replacementCover(newPhoto.copy(site = Site.HANIME)))
        for (url in listOf("http://rule34video.com/i.jpg", "https://notrule34video.com/i.jpg",
            "https://rule34video.com:400/i.jpg", "https://rule34video.com/i?token=temporary",
            "https://rule34video.com/i#temporary", "https://example.net/42.jpg", "")) {
            assertNull(clip.replacementCover(newPhoto.copy(thumbnail = url)))
        }
    }

    @Test fun repeatedVisibleErrorsShareOneCheckAndCooldown() = runTest {
        var calls = 0
        var repairs = 0
        val gate = FolderChecks(AvailabilityIndex(), { _, _ -> calls++; delay(30); newPhoto },
            { _, _ -> repairs++ }, { 1L })
        val first = async { gate.run(clip, false) }
        val second = async { gate.run(clip, false) }
        assertTrue(first.await())
        assertFalse(second.await())
        assertEquals(1, calls)
        assertEquals(1, repairs)
        assertTrue(gate.run(clip, true))
        assertEquals(2, calls)
    }

    @Test fun privateModeAndKnownMissingDoNotProbeOrUpdateCoversAutomatically() = runTest {
        var incognito = true
        val index = AvailabilityIndex().apply { restore(emptySet(), { incognito }, {}) }
        var checks = 0
        val gate = FolderChecks(index, { _, _ -> checks++; newPhoto }, { _, _ -> fail() })
        assertFalse(gate.run(clip, false))
        assertTrue(gate.run(clip, true))
        incognito = false
        val other = clip.copy(id = "5")
        index.report(other.storageId, true, true)
        assertFalse(gate.run(other, false))
        assertEquals(1, checks)
    }

    @Test fun verificationAndRateLimitBackOffOnlyAffectedSite() = runTest {
        for (failure in listOf(VerificationRequired("test"), HttpFailure(429, 120_000), HttpFailure(403))) {
            var now = 0L
            var calls = 0
            val gate = FolderChecks(AvailabilityIndex(), { _, _ -> calls++; throw failure }, { _, _ -> fail() }, { now })
            assertFalse(gate.run(clip, false))
            now = 5_000L
            assertFalse(gate.run(clip.copy(id = "43"), false))
            assertFalse(gate.run(clip.copy(id = "44"), true))
            assertEquals(1, calls)
            assertFalse(gate.run(clip.copy(site = Site.HANIME), true))
            assertEquals(2, calls)
            now = 121_000L
            assertFalse(gate.run(clip, true))
            assertEquals(3, calls)
        }
    }

    @Test fun cancelledProbeDoesNotPublishOrCatchCancellation() = runTest {
        val gate = FolderChecks(AvailabilityIndex(), { _, _ -> throw CancellationException() }, { _, _ -> fail() })
        try { gate.run(clip, false); fail() } catch (_: CancellationException) { Unit }
    }
}
