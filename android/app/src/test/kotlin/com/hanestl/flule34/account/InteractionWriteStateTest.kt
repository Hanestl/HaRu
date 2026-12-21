package com.hanestl.flule34.account

import com.hanestl.flule34.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class InteractionWriteStateTest {
    @Test fun onlyTheReadCanBeRetriedAfterDelivery() = runTest {
        val tasks = Tasks(this)
        var writes = 0
        var reads = 0
        tasks.launchTask(R.string.discussion_send_unconfirmed) {
            writes++
            tasks.readAfterWrite(R.string.discussion_sent_refresh_failed) {
                assertFalse(tasks.writing)
                if (++reads == 1) throw AccountError(R.string.account_verify)
                if (reads == 2) rejected()
            }
        }
        tasks.launchTask { fail("Concurrent send") }
        testScheduler.advanceUntilIdle()
        assertEquals(R.string.account_verify, tasks.error)
        repeat(2) {
            assertTrue(tasks.canRetryRead)
            assertEquals(R.string.discussion_sent_refresh_failed, tasks.failureMessage)
            tasks.retryOr { fail("Wrong refresh") }
            testScheduler.advanceUntilIdle()
        }
        assertEquals(1, writes)
        assertEquals(3, reads)
        assertEquals(0, tasks.error)
        assertFalse(tasks.busy)
        assertFalse(tasks.canRetryRead)
    }

    @Test fun uncertainDeliveryOffersOnlyManualRefresh() = runTest {
        val tasks = Tasks(this)
        var writes = 0
        var refreshes = 0
        tasks.launchTask(R.string.discussion_send_unconfirmed) { writes++; rejected() }
        testScheduler.advanceUntilIdle()
        assertEquals(R.string.discussion_send_unconfirmed, tasks.failureMessage)
        assertFalse(tasks.canRetryRead)
        tasks.retryOr { refreshes++ }
        assertEquals(1, writes)
        assertEquals(1, refreshes)
    }

    @Test fun supersededButtonReadCannotPublishRowsOrFailures() = runTest {
        val channel = DetailReads(this)
        var visible = Actions()
        for (failRead in listOf(true, false)) {
            val gate = CompletableDeferred<Unit>()
            channel.launch({
                gate.await()
                if (failRead) rejected()
                Actions()
            }) { visible = it }
            testScheduler.runCurrent()
            channel.retire()
            channel.launch({ Actions(favorite = true) }) { visible = it }
            testScheduler.runCurrent()
            gate.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertTrue(visible.favorite)
            assertEquals(0, channel.active.error)
        }
    }

    @Test fun previewSwitchesRatingWithoutChangingConfirmedState() {
        val confirmed = Actions(likes = 3, dislikes = 1, disliked = true, favorite = true)
        val preview = confirmed.previewChange(DetailMutation.Like)
        assertTrue(preview.liked)
        assertFalse(preview.disliked)
        assertTrue(preview.favorite)
        assertFalse(confirmed.previewChange(DetailMutation.Membership).favorite)
        assertSame(confirmed, confirmed.previewChange(null))
        assertTrue(confirmed.disliked)
        assertFalse(confirmed.liked)
        assertEquals(3, confirmed.likes)
    }

    @Test fun repeatedAndAnonymousRepliesHaveDistinctLazyKeys() {
        val rows = listOf("", "", "7", "7", ":3:").map { Comment(it, "", "", "", "") }
        val keys = mutableSetOf<String>()
        val original = DiscussionRows(rows).keys
        assertEquals(original, DiscussionRows(listOf(rows.first().copy(id = "new")) + rows).keys.drop(1))
        original.forEach { id ->
            val key = "root:$id"
            assertTrue(keys.add(key))
            assertTrue(keys.add("status:$key"))
            original.forEach { child ->
                assertTrue(keys.add("reply:$key:$child"))
            }
        }
    }
}
