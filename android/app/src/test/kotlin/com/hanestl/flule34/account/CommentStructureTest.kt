package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class CommentStructureTest {
    private fun parse(site: Site, html: String) = AccountParser.comments(site, Jsoup.parse(html, site.base))
    private fun block(html: String) = "<div id=video_comments_video_comments_items>$html</div>"
    private fun fails(site: Site, html: String) {
        assertTrue(runCatching { parse(site, html) }.exceptionOrNull() is AccountError)
    }

    @Test fun r34RequiresVideoBlockAndAcceptsOnlyRecognizableEmptyStates() {
        fails(Site.R34, "<div class=no-data>No comments yet</div>")
        fails(Site.R34, block("<section>Unexpected contents</section>"))
        fails(Site.R34, block("<div class=item data-comment-id=1></div>"))
        fails(Site.R34, block("<div class=row></div>"))
        assertTrue(parse(Site.R34, block("  <!-- empty --> ")).isEmpty())
        assertTrue(parse(Site.R34, block("<span>No comments yet.</span>")).isEmpty())
        assertTrue(parse(Site.R34, block("<div class=no_data></div>")).isEmpty())
    }

    @Test fun missingDiscussionDoesNotHideAnIndependentFavoriteControl() {
        val buttons = "<div class=video-info><div class='button_fav delete'></div></div>"
        val missing = AccountParser.ruleDetail(Jsoup.parse(buttons))
        assertTrue(missing.favorite)
        assertNull(missing.comments)
        assertEquals(emptyList<Comment>(), AccountParser.ruleDetail(Jsoup.parse(buttons + block(""))).comments)
    }

    @Test fun malformedRowsDoNotReplaceACompleteDiscussionWithAPartialOne() {
        val row = "<div class='item row' data-comment-id=7><div class=comment-info>" +
            "<span class=comment-text>Message</span></div></div>"
        assertEquals("Message", parse(Site.R34, block(row)).single().text)
        fails(Site.R34, block(row + "<div class='item row' data-comment-id=8></div>"))
        fails(Site.R34, block(row + row.replace("data-comment-id=7", "")))
        fails(Site.R34, block(row.replace("Message", " ")))
        fails(Site.R34, block(row.replace("=7", "=''")))
        val message = "<div class=report-btn-wrapper><span class=comment-index-text>A</span>" +
            "<span class=comment-index-text>Message</span></div>"
        assertEquals("Message", parse(Site.HANIME, message).single().text)
        fails(Site.HANIME, message + message.replace("Message", " "))
    }

    @Test fun hanimeDistinguishesBlankFragmentsAndEmptyThreadsFromUnexpectedMarkup() {
        for (html in listOf("", "  ", "<div id=reply-start-9></div>", "<p>尚無留言</p>")) {
            assertTrue(parse(Site.HANIME, html).isEmpty())
        }
        fails(Site.HANIME, "<title>Unexpected page</title>")
        fails(Site.HANIME, "<div class=unknown></div>")
        fails(Site.HANIME, "<div id=reply-start-9><div class=comment-index-text>Lost</div></div>")
        fails(Site.HANIME, "<div class=report-btn-wrapper></div>")
    }

    @Test fun warmFailurePreservesRowsAndCacheUntilReadRetrySucceeds() = runTest {
        val cache = HanimeInteractionCache()
        val session = cache.session { null }
        val old = listOf(Comment("7", "A", "Old", "", ""))
        var visible = cache.loadComments(session, "42") { old }
        val warm = CachedDiscussionRead()
        var calls = 0
        warm.start(this, {
            cache.loadComments(session, "42") {
                parse(Site.HANIME, if (++calls == 1) "<div>Unavailable</div>" else "")
            }
        }) { visible = it }
        testScheduler.runCurrent()
        assertSame(old, visible)
        assertSame(old, cache.comments(null, "42"))
        val retry = requireNotNull(warm.failure)
        assertTrue(retry.canRetryRead)
        retry.retryOr { fail("Must retry only the failed read") }
        testScheduler.advanceUntilIdle()
        assertNull(warm.failure)
        assertEquals(2, calls)
        assertTrue(visible.isEmpty())
        assertEquals(visible, cache.comments(null, "42"))
    }

    @Test fun lateWarmResultAndErrorCannotDisplaceManualRefresh() = runTest {
        val warm = CachedDiscussionRead()
        for (failRead in listOf(false, true)) {
            val gate = CompletableDeferred<Unit>()
            warm.start(this, {
                gate.await()
                if (failRead) rejected()
                emptyList()
            }) { fail("Obsolete rows published") }
            testScheduler.runCurrent()
            warm.retire()
            gate.complete(Unit)
            testScheduler.advanceUntilIdle()
            assertNull(warm.failure)
        }
    }
}
