package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.translate.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ProgressiveSearchTest {
    private val listing = Listing(Site.R34, null, "星光", Filters().set("minRating", "75"), "")
    private val direct = Video(Site.R34, "10", "Direct", "")
    private val translated = direct.copy(id = "11", title = "Star")

    @Test fun previewPrecedesCatalogAndFinalMergeKeepsFilterAndRanking() = runTest {
        val gate = CompletableDeferred<Unit>()
        val shown = CompletableDeferred<List<Video>>()
        val calls = mutableListOf<String>()
        val page = async {
            listing.loadFeedResult(1, { gate.await(); listOf(translated) }, ReverseSearchPages(),
                onDirect = { shown.complete(it) }) { _, term, number, params ->
                calls += term
                assertEquals(1, number)
                assertEquals("75", params["minRating"])
                if (term == listing.query) FeedPage(listOf(direct, direct, direct.copy(site = Site.HANIME)))
                else FeedPage(listOf(translated, direct.copy(id = "12")))
            }
        }
        assertEquals(listOf(direct), shown.await())
        assertFalse(page.isCompleted)
        assertEquals(listOf(listing.query), calls)
        gate.complete(Unit)
        assertEquals(listOf(translated, direct), page.await().videos)
        assertEquals(listOf(listing.query, translated.title), calls)
    }

    @Test fun cancellationAfterPreviewDoesNotAdvanceTheCursorOrScheduleAliases() = runTest {
        val timeline = Timeline()
        val started = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        val task = launch {
            timeline.loadPage(1, false) { page ->
                listing.loadFeedResult(page, { listOf(translated) }, timeline.reverseSearch,
                    aliases = { listOf("Alias") }, onDirect = { timeline.videos = it }) { _, term, _, _ ->
                    requests += term
                    if (term == listing.query) FeedPage(listOf(direct)) else {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                }
            }
        }
        started.await()
        assertEquals(listOf(direct), timeline.videos)
        task.cancelAndJoin()
        assertEquals(listOf(listing.query, translated.title), requests)
        assertEquals(1, timeline.next)
        assertEquals(0, timeline.failed)
        assertFalse(timeline.busy)
    }

    @Test fun rateLimitedAliasLeavesPreviewRetryableAndPageTwoDoesNotPreview() = runTest {
        val timeline = Timeline()
        var previews = 0
        var limited = true
        val load: suspend (Int) -> FeedPage = { page ->
            listing.loadFeedResult(page, { emptyList() }, timeline.reverseSearch, { listOf("Alias") },
                onDirect = { previews++; timeline.videos = it }) { _, term, number, _ ->
                if (term == "Alias" && limited) throw HttpFailure(429)
                FeedPage(if (term == listing.query && number == 1) listOf(direct) else emptyList())
            }
        }
        timeline.loadPage(1, false, load)
        assertEquals(1, timeline.failed)
        assertEquals(1, timeline.next)
        assertEquals(listOf(direct), timeline.videos)
        limited = false
        timeline.loadPage(1, false, load)
        timeline.loadPage(2, false, load)
        assertEquals(2, previews)
        assertEquals(0, timeline.failed)
        assertFalse(timeline.more)
    }

    @Test fun limitedOriginalStopsAliasReadsWithoutDiscardingTheDirectPreview() = runTest {
        val timeline = Timeline()
        val terms = mutableListOf<String>()
        timeline.loadPage(1, false) { page ->
            listing.loadFeedResult(page, { listOf(translated) }, timeline.reverseSearch,
                aliases = { listOf("Later") }, onDirect = { timeline.videos = it }) { _, term, _, _ ->
                terms += term
                if (term != listing.query) throw HttpFailure(429)
                FeedPage(listOf(direct))
            }
        }
        assertEquals(listOf(listing.query, translated.title), terms)
        assertEquals(listOf(direct), timeline.videos)
        assertEquals(com.hanestl.flule34.network.LoadIssue.RATE_LIMIT, timeline.issue)
        assertEquals(1, timeline.failed)
    }

    @Test fun backgroundAliasesPreservePriorityAndExactSingleCharacterFilter() = runTest {
        val rows = listOf(
            Entry(Term(RULE, ZH, "tag", "star"), user = Layer("星", "Star")),
            Entry(Term(RULE, ZH, "tag", "sparkle"), user = Layer("星光", "Sparkle")),
            Entry(Term(RULE, ZH, "category", "star"), user = Layer("星", "Star")),
        )
        val terms = TranslationQuery.from(rows, ZH, "星")
        assertEquals(listOf("Star"), terms.directoryAliases("tag", filter = true))
        assertEquals(listOf("Star", "Sparkle"), terms.directoryAliases("tag"))
        assertEquals("tag", terms.directoryKind(Site.R34, "Star"))
        assertNull(terms.directoryKind(Site.HANIME, "Star"))
        assertTrue(terms.directoryAliases("model").isEmpty())
    }
}
