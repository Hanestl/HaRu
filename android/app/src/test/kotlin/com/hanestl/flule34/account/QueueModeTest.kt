package com.hanestl.flule34.account

import com.hanestl.flule34.Detail
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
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

    @Test fun manualNextWrapsOnlyInRepeatAll() {
        QueueMode.entries.forEach { assertEquals(QueueStep.Select(1), it.next(0, 2)) }
        assertEquals(QueueStep.End, QueueMode.ORDER.next(1, 2))
        assertEquals(QueueStep.End, QueueMode.ONE.next(1, 2))
        assertEquals(QueueStep.Select(0), QueueMode.ALL.next(1, 2))
        assertEquals(QueueStep.End, QueueMode.ALL.next(0, 0))
    }

    @Test fun emptyLastPageReplaysOnlyTheSoleItemInRepeatAll() {
        assertEquals(QueueStep.Replay, QueueMode.ALL.next(0, 1))
        assertEquals(QueueStep.End, QueueMode.ORDER.next(0, 1))
        assertEquals(QueueStep.End, QueueMode.ONE.next(0, 1))
    }

    @Test fun lookAheadNeverFetchesRuleDetailsAndStopsAfterTwo() {
        val videos = List(5) { Video(Site.HANIME, it.toString(), "", "") }
        assertEquals(videos.subList(1, 3), lookAhead(videos, 0))
        val mixed = videos.toMutableList()
        mixed[2] = mixed[2].copy(site = Site.R34)
        assertEquals(listOf(mixed[1]), lookAhead(mixed, 0))
        assertTrue(lookAhead(mixed, 1).isEmpty())
        assertTrue(lookAhead(mixed, 4).isEmpty())
    }
}
