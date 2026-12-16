package com.hanestl.flule34.downloads

import com.hanestl.flule34.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DownloadRulesTest {
    private val video = Video(Site.R34, "4505897", "测试视频", "https://rule34video.com/video/4505897/name/")
    private val row = Download("id", "task", video, "720p", "clip.mp4", "running", 1, 524288, "", "")

    @Test fun removalFeedbackSeparatesNoMatchFromPartialAndTotalFailure() {
        assertEquals(R.string.downloads_no_match, RemovalResult(0, 0).messageId)
        assertEquals(R.string.downloads_removed, RemovalResult(3, 3).messageId)
        val partial = RemovalResult(5, 3)
        assertEquals(R.string.downloads_partial_result, partial.messageId)
        assertEquals(2, partial.failed)
        assertEquals(R.string.downloads_partial_result, RemovalResult(1, 0).messageId)
        assertThrows(IllegalArgumentException::class.java) { RemovalResult(1, 2) }
    }

    @Test fun downloadOperationsRejectOverlapsAndReleaseOnCancelOrError() = runTest {
        val operations = DownloadOperations()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            operations.run(listOf("one")) { awaitCancellation() }
        }
        assertTrue("one" in operations)
        operations.run(listOf("one")) { fail("duplicate action") }
        operations.run(listOf("two", "one")) { fail("overlapping batch") }
        assertFalse("two" in operations)
        var calls = 0
        operations.run(listOf("two")) { calls++ }
        assertEquals(1, calls)
        first.cancelAndJoin()
        assertFalse(operations.busy)
        val failure = runCatching { operations.run(listOf("one", "two")) { throw IOException() } }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertFalse(operations.busy)
        operations.run(listOf("one")) { calls++ }
        assertEquals(2, calls)
    }

    @Test fun progressDistinguishesConnectingUnknownAndValidatedFiles() {
        assertNull(row.displayProgress(null))
        assertNull(row.copy(bytes = 65535).displayProgress(null))
        assertEquals(.125f, row.copy(bytes = 65536).displayProgress(null))
        assertNull(row.copy(state = "queued", total = 0).displayProgress(null))
        assertEquals(.5f, row.copy(state = "paused", bytes = 262144).displayProgress(null))
        val done = row.copy(state = "complete", path = "offline")
        assertEquals(1f, done.displayProgress(DownloadFileStatus.VALID))
        assertEquals(0f, done.displayProgress(DownloadFileStatus.INVALID))
        assertEquals(0f, done.copy(path = "").displayProgress(null))
    }

    @Test fun summaryUsesCompletedFilesOnlyAndFallsBackToBytes() {
        val done = row.copy(state = "complete", total = 100, bytes = 85)
        val rows = listOf(row, done, done.copy(total = 0), row.copy(state = "failed"))
        assertEquals(DownloadSummary(2, 185L), rows.downloadSummary())
        assertEquals(DownloadSummary(0, 0L), emptyList<Download>().downloadSummary())
    }

    @Test fun queuedTransfersFollowLimitChangesAndSkipCancelledWaiters() = runTest {
        var limit = 1
        val slots = DownloadSlots { limit }
        val started = mutableListOf<Int>()
        val gates = List(5) { CompletableDeferred<Unit>() }
        val jobs = gates.mapIndexed { index, gate ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                slots.withSlot { started += index; gate.await() }
            }
        }
        assertEquals(listOf(0), started)
        jobs[1].cancelAndJoin()
        limit = 2
        slots.drain()
        yield()
        assertEquals(listOf(0, 2), started)
        limit = 1
        gates[0].complete(Unit)
        jobs[0].join()
        yield()
        assertEquals(listOf(0, 2), started)
        gates[2].complete(Unit)
        jobs[2].join()
        yield()
        assertEquals(listOf(0, 2, 3), started)
        jobs[3].cancelAndJoin()
        gates[4].complete(Unit)
        jobs[4].join()
        assertEquals(listOf(0, 2, 3, 4), started)
    }

    @Test fun cancellationAfterGrantReturnsTheSlotBeforeTransferStarts() = runTest {
        var limit = 0
        val slots = DownloadSlots { limit }
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) { slots.withSlot { fail("cancelled transfer started") } }
        limit = 1
        slots.drain()
        waiting.cancelAndJoin()
        assertEquals(42, slots.withSlot { 42 })
    }

    @Test fun notificationDenialOrDismissalDoesNotBlockDownloads() {
        for (download in listOf(true, false)) {
            val step = permissionStep(33, download, false, false)
            assertEquals(PermissionStep.NOTIFICATIONS, step)
            assertTrue(step.canProceed(false))
            assertTrue(step.canProceed(null))
            assertEquals(PermissionStep.NONE, permissionStep(36, download, false, true))
            assertEquals(PermissionStep.NONE, permissionStep(32, download, false, false))
        }
    }

    @Test fun onlyLegacyPublicDownloadsRequireWritePermission() {
        val step = permissionStep(28, true, false, true)
        assertEquals(PermissionStep.STORAGE, step)
        assertFalse(step.canProceed(false))
        assertFalse(step.canProceed(null))
        assertTrue(step.canProceed(true))
        assertEquals(PermissionStep.NONE, permissionStep(28, true, true, false))
        assertEquals(PermissionStep.NONE, permissionStep(28, false, false, false))
        assertEquals(PermissionStep.NONE, permissionStep(29, true, false, false))
    }

    @Test fun completedDownloadsOnlyRetryWhenMissingPathOrConfirmedInvalid() {
        val missing = row.copy(state = "complete")
        assertTrue(missing.canRetry(null))
        assertTrue(missing.copy(path = "  ").canRetry(DownloadFileStatus.UNAVAILABLE))
        assertFalse(missing.canDeleteFile(missing))
        val stored = missing.copy(path = "content://downloads/42")
        assertFalse(stored.canRetry(null))
        assertFalse(stored.canRetry(DownloadFileStatus.VALID))
        assertFalse(stored.canRetry(DownloadFileStatus.UNAVAILABLE))
        assertTrue(stored.canRetry(DownloadFileStatus.INVALID))
        assertFalse(row.canRetry(null))
        assertTrue(row.copy(state = "paused").canRetry(null))
    }

    @Test fun migratedTasksRequireAnExactLocalFile() {
        val legacy = row.copy(path = "content://downloads/42")
        assertEquals("complete", legacy.legacyRecovery { it.matches("clip.mp4", 524288) })
        assertEquals("paused", legacy.legacyRecovery { it.matches("wrong.mp4", 524288) })
        assertEquals("paused", legacy.legacyRecovery { it.matches("clip.mp4", 123) })
        assertEquals("paused", legacy.copy(total = 0).legacyRecovery { error("unknown size") })
        assertEquals("paused", row.legacyRecovery { error("unknown path") })
    }

    @Test fun migratedTasksLeaveNativeAndTerminalStatesAlone() {
        assertNull(row.copy(task = TASK_PREFIX + "job").legacyRecovery { error("native") })
        listOf("paused", "complete", "canceled", "failed", "not_found").forEach { state ->
            assertNull(row.copy(state = state).legacyRecovery { error("terminal") })
        }
    }

    @Test fun legacyIdentifiersAreSiteAndQualitySpecific() {
        val hanime = video.copy(site = Site.HANIME)
        assertEquals("flule34_4505897_720p", video.recordId(" 720p "))
        assertEquals("flule34_hanime1_4505897_720p", hanime.recordId("720p"))
        assertNotEquals(video.recordId("720p"), video.recordId("1080p"))
        assertEquals("测试视频_4505897_720p.mp4", video.filename("720p"))
        assertEquals("测试视频_hanime1_4505897_720p.mp4", hanime.filename("720p"))
        assertEquals("4505897", video.storageKey)
        assertEquals("hanime1:4505897", hanime.storageKey)
        assertEquals("https://hanime1.me/watch?v=4505897", restoreVideo(hanime.storageKey, "", "").url)
        assertEquals(Site.R34, restoreVideo(video.storageKey, "", "").site)
    }

    @Test fun namesAreSafeForPublicStorage() {
        val odd = video.copy(id = "../01", title = "a/b:*?\\c\u0000")
        assertEquals("a_b____c___01_hd_720.mp4", odd.filename("hd/720"))
        assertEquals("video_4505897_720p.mp4", video.copy(title = " ").filename("720p"))
        val longName = video.copy(title = "字幕".repeat(200), id = "9".repeat(80)).filename("2160p (4K)")
        assertTrue(longName.toByteArray().size <= 240)
        assertTrue(longName.endsWith("_2160p (4K).mp4"))
    }

    @Test fun progressIsThrottledByTimeBytesOrRatio() {
        assertFalse(persistProgress(499, 50, 10000))
        assertTrue(persistProgress(500, 50, 10000))
        assertTrue(persistProgress(100, 1024 * 1024L, 0))
        assertTrue(persistProgress(100, 100, 10000))
        assertFalse(persistProgress(500, -1, 10000))
        assertFalse(persistProgress(499, 100, 0))
    }

    @Test fun statusDoesNotMisrepresentSmallOrUnknownTransfers() {
        assertTrue(row.connecting)
        assertFalse(row.copy(bytes = 65536).connecting)
        assertNull(row.copy(total = 0).progress)
        assertEquals(0.5f, row.copy(bytes = 262144).progress!!, 0f)
        assertEquals(1f, row.copy(bytes = 800000).progress!!, 0f)
        assertFalse(row.copy(state = "paused").active)
        assertTrue(row.copy(state = "waiting_to_retry").active)
    }

    @Test fun invalidFilesCannotBePlayedOrDeletedAsVerifiedVideos() {
        assertTrue(row.matches("clip.mp4", 524288))
        assertFalse(row.matches("renamed.mp4", 524288))
        assertFalse(row.matches("clip.mp4", 524287))
        assertFalse(row.copy(total = 0).matches("clip.mp4", 0))
        assertTrue(row.copy(total = 0).matches("clip.mp4", 245))
    }

    @Test fun unknownProviderMetadataDoesNotProveInvalidity() {
        assertEquals(DownloadFileStatus.UNAVAILABLE, row.classifyFile("clip.mp4", -1))
        assertEquals(DownloadFileStatus.UNAVAILABLE, row.classifyFile("", row.total))
        assertEquals(DownloadFileStatus.INVALID, row.classifyFile("clip.mp4", row.total - 1))
        assertEquals(DownloadFileStatus.VALID, row.classifyFile("clip.mp4", row.total))
    }

    @Test fun fileDeletionRequiresCompleteUnchangedIdentity() {
        val selected = row.copy(state = "complete", path = "content://downloads/42")
        assertTrue(selected.canDeleteFile(selected))
        for (candidate in listOf(selected.copy(path = ""), selected.copy(name = ""),
            selected.copy(total = 0), selected.copy(state = "running"))) {
            assertFalse(candidate.canDeleteFile(candidate))
        }
        for (changed in listOf(selected.copy(path = "content://downloads/43"),
            selected.copy(name = "other.mp4"), selected.copy(total = selected.total + 1),
            selected.copy(task = "replacement"), selected.copy(id = "other"))) {
            assertFalse(changed.canDeleteFile(selected))
        }
    }

    @Test fun ignoredRangeTruncatesAndValidPartialAppends() {
        assertEquals(ByteRange(0, 1024), responseRange(200, null, 1024, 256))
        assertEquals(ByteRange(0, 0), responseRange(200, null, -1, 0))
        assertEquals(ByteRange(256, 1024), responseRange(206, "bytes 256-1023/1024", 768, 256))
    }

    @Test fun boundedRangesUseSegmentLengthAndKeepTheResourceTotal() {
        assertEquals(ByteRange(3, 9, 6), responseRange(206, "bytes 3-5/9", 3, 3))
        assertEquals(ByteRange(3, 9, 6), responseRange(206, "bytes 3-5/9", -1, 3))
        assertThrows(IOException::class.java) { responseRange(206, "bytes 3-5/9", 6, 3) }
    }

    @Test fun inconsistentOrOverlappingRangesAreRejected() {
        for (range in listOf(null, "bytes 0-1023/1024", "bytes 256-255/1024", "bytes 256-1024/1024",
            "bytes 256-1023/*", "bytes 256-9223372036854775807/1024")) {
            assertThrows(IOException::class.java) { responseRange(206, range, -1, 256) }
        }
        assertThrows(IOException::class.java) { responseRange(206, "bytes 256-1023/1024", 767, 256) }
        assertThrows(IOException::class.java) { responseRange(416, null, -1, 256) }
    }

    @Test fun cancellationDuringPublicationStopsBeforeTheNextChunk() = runTest {
        var writes = 0
        val job = launch {
            val writer = currentCoroutineContext().job
            val sink = object : java.io.OutputStream() {
                override fun write(b: Int) = error("expected buffered writes")
                override fun write(b: ByteArray, off: Int, len: Int) {
                    writes++
                    writer.cancel()
                }
            }
            ByteArray(512 * 1024).inputStream().copyDownloadTo(sink)
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, writes)
    }

    @Test fun playlistsAreNotDownloadedAsVideoFiles() {
        assertTrue(Stream("https://example.org/signed?id=1", "720p").downloadable)
        assertTrue(Stream("https://example.org/clip.webm", "720p").downloadable)
        assertFalse(Stream("http://example.org/clip.mp4", "720p").downloadable)
        assertFalse(Stream("https://example.org/list.MPD#track", "720p").downloadable)
        assertFalse(Stream("https://example.org/live", "DASH").downloadable)
        assertTrue(Stream("https://example.org/clip.mp4?sig=1", "720p").downloadable)
        assertFalse(Stream("https://example.org/clip.m3u8?x=1", "720p").downloadable)
        assertFalse(Stream("https://example.org/master", "HLS").downloadable)
        assertFalse(Stream("file:///clip.mp4", "720p").downloadable)
    }
}
