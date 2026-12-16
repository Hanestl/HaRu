package com.hanestl.flule34.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ReplyThreadsRefreshTest {
    private val root = Comment("root", "Author", "Root", "", "", replies = 1)
    private val first = Comment("1", "Guest", "First", "", "")
    private val latest = listOf(first, first.copy(id = "2", text = "Second"))

    @Test fun refreshReloadsExpandedAndInvalidatesCollapsedUntilReopened() = runTest {
        val threads = ReplyThreads()
        val folded = root.copy(id = "folded")
        for (id in listOf(root.id, folded.id, "removed")) threads.refresh(id) { listOf(first) }
        threads.toggleCached(folded.id)
        val calls = mutableListOf<String?>()
        val fetch: suspend (String?) -> List<Comment> = { id ->
            calls.add(id)
            latest
        }

        threads.refreshExpanded(listOf(root.copy(replies = 2), folded.copy(replies = 2)), this, fetch)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(root.id), calls)
        assertEquals(latest, threads.visible(root.id))
        assertNull(threads.visible(folded.id))
        assertFalse(threads.toggleCached("removed"))

        threads.toggle(folded.id, this, fetch)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(root.id, folded.id), calls)
        assertEquals(latest, threads.visible(folded.id))
    }

    @Test fun lateReadsCannotOverwriteRefreshedRepliesOrReviveFoldedCache() = runTest {
        val threads = ReplyThreads()
        val folded = root.copy(id = "folded")
        val gate = CompletableDeferred<Unit>()
        for (id in listOf(root.id, folded.id)) threads.toggle(id, this) { gate.await(); listOf(first) }
        testScheduler.runCurrent()
        threads.toggleCached(folded.id)

        threads.refreshExpanded(listOf(root, folded), this) { latest }
        testScheduler.runCurrent()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(latest, threads.visible(root.id))
        assertFalse(threads.toggleCached(folded.id))
    }

    @Test fun failedRefreshKeepsVisibleRepliesAndRetriesOnlyTheRead() = runTest {
        val threads = ReplyThreads()
        threads.refresh(root.id) { listOf(first) }
        val calls = mutableListOf<String?>()
        threads.refreshExpanded(listOf(root), this) { id ->
            calls.add(id)
            if (calls.size == 1) throw IOException("Offline")
            latest
        }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(first), threads.visible(root.id))
        requireNotNull(threads.request(root.id)).retryOr { error("Unexpected parent refresh") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(root.id, root.id), calls)
        assertEquals(latest, threads.visible(root.id))
        assertNull(threads.request(root.id))
    }
}
