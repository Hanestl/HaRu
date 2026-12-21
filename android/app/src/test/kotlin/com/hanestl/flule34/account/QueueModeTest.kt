package com.hanestl.flule34.account

import com.hanestl.flule34.Detail
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueueModeTest {
    @Test fun queueDetailsAreScopedBySiteAndFailedLoadsCanRetry() = runBlocking {
        val cache = QueueDetails()
        val video = Video(Site.R34, "1", "First", "")
        val failure = runCatching { cache.get(video) { error("offline") } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        val first = cache.get(video) { Detail(it, emptyList()) }
        assertSame(first, cache.get(video.copy(title = "Updated")) { error("Duplicate request") })
        val other = cache.get(video.copy(site = Site.HANIME)) { Detail(it, emptyList()) }
        assertEquals(Site.HANIME, other.video.site)
    }

    @Test fun queueDetailsKeepOnlySixSuccessfulLoads() = runBlocking {
        val cache = QueueDetails()
        val videos = List(7) { Video(Site.R34, it.toString(), "", "") }
        val loaded = videos.map { video -> cache.get(video) { Detail(it, emptyList()) } }
        videos.drop(1).forEachIndexed { i, video ->
            assertSame(loaded[i + 1], cache.get(video) { error("Unexpected eviction") })
        }
        assertNotSame(loaded.first(), cache.get(videos.first()) { Detail(it, emptyList()) })
    }

    private val a = Video(Site.R34, "1", "A", "")
    private val b = Video(Site.HANIME, "1", "B", "")
    private val c = Video(Site.R34, "3", "C", "")
    private val items = listOf(a, b, c)

    @Test fun modesRestoreAndStopDoesNotAdvanceOrPreload() {
        assertEquals(QueueMode.ALL, QueueMode.restore(null))
        assertEquals(QueueMode.ALL, QueueMode.restore("ORDER"))
        val order = QueueTraversal()
        for (mode in QueueMode.entries) {
            assertEquals(mode, QueueMode.restore(mode.name))
            if (mode.advances) continue
            assertNull(order.preload(items, 0, mode, true, emptySet()))
            assertEquals(QueueStep.Select(1), order.step(items, 0, mode, true, emptySet()))
            assertEquals(QueueStep.End, order.step(items, 2, mode, true, emptySet()))
        }
    }

    @Test fun preloadFollowsLiveOrderAndWrapsOnlyWhenComplete() {
        val videos = listOf(c, a, b)
        val order = QueueTraversal()
        assertEquals(a, order.preload(videos, 0, QueueMode.ALL, true, emptySet()))
        assertEquals(b, order.preload(videos, 0, QueueMode.ALL, true, setOf("1")))
        assertNull(order.preload(videos, 2, QueueMode.ALL, false, emptySet()))
        assertEquals(a, order.preload(videos, 2, QueueMode.ALL, true, setOf("3")))
        assertNull(order.preload(videos, 2, QueueMode.ALL, true, setOf("1", "3")))
        assertNull(order.preload(listOf(a), 0, QueueMode.ALL, true, emptySet()))
        assertNull(order.preload(videos, -1, QueueMode.ALL, true, emptySet()))
        assertEquals(QueueStep.Select(2), order.step(videos, 0, QueueMode.ALL, true, emptySet(), backwards = true))
        assertEquals(QueueStep.Append, order.step(videos, 2, QueueMode.ALL, false, emptySet()))
    }

    @Test fun randomizedCyclesConsumeThePredictedItemAcrossSitesWithoutRepeats() {
        val videos = List(30) { i -> Video(if (i % 2 == 0) Site.R34 else Site.HANIME, (i / 2).toString(), "Track $i", "") }
        val order = QueueTraversal(kotlin.random.Random(42))
        var index = 5
        order.played(null, videos[index], QueueMove.PICK)
        repeat(12) { round ->
            val expected = videos.toMutableSet()
            if (round == 0) expected.remove(videos[index])
            repeat(expected.size) {
                val predicted = requireNotNull(order.preload(videos, index, QueueMode.RANDOM, true, emptySet()))
                assertSame(predicted, order.preload(videos, index, QueueMode.RANDOM, true, emptySet()))
                val next = order.step(videos, index, QueueMode.RANDOM, true, emptySet()) as QueueStep.Select
                assertSame(predicted, videos[next.index])
                assertNotEquals(index, next.index)
                assertTrue(expected.remove(predicted))
                order.played(videos[index], predicted, QueueMove.FORWARD)
                index = next.index
            }
            assertTrue(expected.isEmpty())
        }
    }

    @Test fun randomStepsFollowHistoryAfterPickingAndKeepTheReservedSuccessor() {
        val order = QueueTraversal(kotlin.random.Random(31))
        val predicted = requireNotNull(order.preload(items, 0, QueueMode.RANDOM, true, emptySet()))
        val index = items.indexOf(predicted)
        order.played(a, predicted, QueueMove.FORWARD)
        val remaining = items.single { it != a && it != predicted }
        assertEquals(remaining, order.preload(items, index, QueueMode.RANDOM, true, emptySet()))
        assertEquals(QueueStep.Select(0), order.step(items, index, QueueMode.RANDOM, true, emptySet(), backwards = true))
        order.played(predicted, a, QueueMove.BACK)
        assertEquals(predicted, order.preload(items, 0, QueueMode.RANDOM, true, emptySet()))
        order.played(a, predicted, QueueMove.FORWARD)
        assertEquals(remaining, order.preload(items, index, QueueMode.RANDOM, true, emptySet()))
        order.played(predicted, a, QueueMove.BACK)
        order.played(a, remaining, QueueMove.PICK)
        assertEquals(QueueStep.Select(0), order.step(items, items.indexOf(remaining), QueueMode.RANDOM, true, emptySet(), true))
        order.reset()
        assertEquals(QueueStep.End, order.step(items, 0, QueueMode.RANDOM, true, emptySet(), backwards = true))
    }

    @Test fun randomAppendsBeforeNextRoundAndDropsOnlyInvalidPredictions() {
        val order = QueueTraversal(kotlin.random.Random(19))
        val page = items.take(2)
        assertEquals(b, order.preload(page, 0, QueueMode.RANDOM, false, emptySet()))
        assertEquals(b, order.preload(items, 0, QueueMode.RANDOM, false, emptySet()))
        assertEquals(c, order.preload(items, 0, QueueMode.RANDOM, false, setOf(b.storageId)))
        order.played(a, c, QueueMove.FORWARD)
        assertNull(order.preload(items, 2, QueueMode.RANDOM, false, setOf(b.storageId)))
        assertEquals(QueueStep.Append, order.step(items, 2, QueueMode.RANDOM, false, setOf(b.storageId)))
        assertEquals(b, order.preload(items, 2, QueueMode.RANDOM, true, emptySet()))
        val invalid = items.map { it.storageId }.toSet()
        assertEquals(QueueStep.End, order.step(items, 2, QueueMode.RANDOM, true, invalid))
    }
}
