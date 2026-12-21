package com.hanestl.flule34.account

import com.hanestl.flule34.Detail
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalQueueTest {
    private val a = Video(Site.R34, "7", "R", "")
    private val b = Video(Site.HANIME, "7", "H", "")
    private val c = Video(Site.R34, "8", "Last", "")
    private val items = listOf(a, b, c)
    private fun detail(video: Video) = Detail(video, emptyList())

    @Test fun fullSnapshotPreservesFilterOrderAndResolvesStartBySiteAndId() {
        val page = List(301) { a.copy(id = (it + 100).toString()) }
        val input = (page + items + a.copy(title = "Duplicate")).toMutableList()
        val queue = LocalQueue(input)
        input.clear()
        assertEquals(page + items, queue.videos)
        assertEquals(page.first(), queue.start(null))
        assertEquals(b, queue.start(b.copy(title = "Changed")))
        assertNull(queue.start(b.copy(id = "8")))
        assertNull(LocalQueue(emptyList()).start(null))
    }

    @Test fun randomNeverChangesTheFilteredSnapshot() {
        val queue = LocalQueue(items)
        val order = QueueTraversal()
        val next = order.preload(queue.videos, 1, QueueMode.RANDOM, true, emptySet())!!
        assertNotEquals(b, next)
        order.played(b, next, QueueMove.FORWARD)
        assertEquals(items, queue.videos)
        order.reset()
        assertEquals(items, queue.videos)
    }

    private suspend fun pickFrom(
        videos: List<Video>, start: Int, backwards: Boolean, wrap: Boolean,
        invalid: () -> Set<String>, load: suspend (Int, Video) -> Detail,
    ): Pair<Int, Detail>? {
        if (start !in videos.indices) return null
        val order = QueueTraversal()
        val tried = mutableSetOf<String>()
        var at = start
        while (true) {
            val item = videos[at]
            queueDetail(item, invalid) { load(at, it) }?.let { return at to it }
            tried.add(item.storageId)
            val mode = if (wrap) QueueMode.ALL else QueueMode.STOP
            val step = order.step(videos, start, mode, true, invalid() + tried, backwards)
            at = (step as? QueueStep.Select)?.index ?: return null
        }
    }

    @Test fun skipKnownAndNewlyConfirmedInvalidWithoutCallingTheWrongSite() = runBlocking {
        val invalid = mutableSetOf(a.storageId)
        val calls = mutableListOf<Video>()
        val picked = pickFrom(items, 0, backwards = false, wrap = false, invalid = { invalid }) { _, video ->
            calls.add(video)
            if (video == b) {
                invalid.add(b.storageId)
                error("Confirmed deletion")
            }
            detail(video)
        }
        assertEquals(listOf(b, c), calls)
        assertEquals(2 to detail(c), picked)
    }

    @Test fun directionWrapAndStopDoNotChangeTheChosenStartingPoint() = runBlocking {
        val invalid = setOf(b.storageId, c.storageId)
        suspend fun pick(backwards: Boolean, wrap: Boolean) =
            pickFrom(items, 2, backwards, wrap, { invalid }) { _, video -> detail(video) }
        assertNull(pick(backwards = false, wrap = false))
        assertEquals(0 to detail(a), pick(backwards = true, wrap = false))
        assertEquals(0 to detail(a), pick(backwards = false, wrap = true))
    }

    @Test fun repeatAllExhaustsMixedQueueAtMostOnceEvenIfAvailabilityChangesDuringLoad() = runBlocking {
        val invalid = mutableSetOf<String>()
        val calls = mutableListOf<Video>()
        val result = pickFrom(items, 1, backwards = false, wrap = true, invalid = { invalid }) { _, video ->
            calls.add(video)
            check(calls.size <= items.size)
            invalid.clear()
            invalid.add(video.storageId)
            detail(video)
        }
        assertNull(result)
        assertEquals(listOf(b, c, a), calls)
        assertNull(pickFrom(emptyList(), 0, false, true, { emptySet() }) { _, _ -> error("Empty queue") })
    }

    @Test fun networkErrorsAndCancellationNeverSilentlyAdvance() = runBlocking {
        for (failure in listOf(IllegalStateException("Offline"), CancellationException("Closed"))) {
            val calls = mutableListOf<Video>()
            val invalid = mutableSetOf<String>()
            val thrown = runCatching {
                pickFrom(items, 1, false, true, { invalid }) { _, video ->
                    calls.add(video)
                    if (failure is CancellationException) invalid.add(video.storageId)
                    throw failure
                }
            }.exceptionOrNull()
            assertSame(failure, thrown)
            assertEquals(listOf(b), calls)
        }
    }
}
