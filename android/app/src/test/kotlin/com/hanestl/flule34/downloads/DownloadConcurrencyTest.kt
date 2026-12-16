package com.hanestl.flule34.downloads

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DownloadConcurrencyTest {
    @Test fun waitingForOneFileDoesNotBlockAnotherRecordOrSplitTheSameLock() = runTest {
        val actions = DownloadLocks()
        val files = DownloadLocks()
        // These ids collided in the old array of file locks.
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val worker = launch(start = CoroutineStart.UNDISPATCHED) {
            files.withLock("Aa") { awaitCancellation() }
        }
        val pause = launch(start = CoroutineStart.UNDISPATCHED) {
            actions.withLock("Aa") { files.withLock("Aa") { Unit } }
        }
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
            actions.withLock("Aa") { fail("cancelled waiter ran") }
        }
        cancelled.cancelAndJoin()
        val remove = launch(start = CoroutineStart.UNDISPATCHED) {
            actions.withLock("Aa") { assertTrue(pause.isCompleted) }
        }
        val other = launch(start = CoroutineStart.UNDISPATCHED) {
            actions.withLock("BB") { files.withLock("BB") { Unit } }
        }
        assertTrue(other.isCompleted)
        assertFalse(pause.isCompleted)
        assertFalse(remove.isCompleted)
        worker.cancelAndJoin()
        joinAll(pause, remove)
    }

    @Test fun progressDoesNotInvalidateTheListOrLeakAcrossGenerations() {
        val changes = DownloadChanges()
        changes.progressed("unrelated", 1, 2)
        repeat(1_000) { changes.progressed("first", it.toLong(), 1_000) }
        assertEquals(0L, changes.records.value)
        assertEquals(DownloadProgress(999, 1_000), changes.progress.value["first"])
        changes.changed("first")
        assertEquals(1L, changes.records.value)
        assertNull(changes.progress.value["first"])
        assertEquals(DownloadProgress(1, 2), changes.progress.value["unrelated"])
    }

    @Test fun cancelledBatchPublishesCommittedChangesWithoutDelayingOtherDownloads() = runTest {
        val changes = DownloadChanges()
        changes.progressed("retired", 1, 2)
        val removal = launch(start = CoroutineStart.UNDISPATCHED) {
            changes.batch { changed ->
                changed("retired")
                changed("deleted")
                awaitCancellation()
            }
        }
        assertNull(changes.progress.value["retired"])
        assertEquals(0L, changes.records.value)
        changes.changed("single")
        changes.progressed("running", 5, 10)
        assertEquals(1L, changes.records.value)
        removal.cancelAndJoin()
        assertEquals(2L, changes.records.value)
        assertEquals(DownloadProgress(5, 10), changes.progress.value["running"])
    }
}
