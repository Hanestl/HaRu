package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class R34ShelfEvidenceTest {
    private val owner = "19"
    private var time = 0L
    private val cache = R34Favorites(nowMillis = { time })
    private val list = "list_videos_my_favourite_videos_items"
    private val identity = "<script>var config={userId:19}</script>"
    private val zero = "$identity<div id=$list class=fs-list data-total=0></div>"
    private fun hit(id: String) = "<div id=$list><div class='item thumb'><a href=/video/$id/title/>Title</a></div></div>"

    private fun publish(html: String, number: Int = 1, before: R34Favorites.Snapshot = cache.beginShelf(owner)) {
        val path = pagePath(Site.R34, owner, Shelf.FAVORITES, number, null, "latest")
        val page = parseShelfPage(Site.R34, Shelf.FAVORITES, null, path, html)
        cache.listed(owner, before, page.videos, page.empty && confirmsEmptyFavorites(owner, number, html))
    }

    private suspend fun detail(id: String, fetch: suspend () -> Actions = { Actions() }) =
        cache.load(id, { owner }, fetch)

    @Test fun verifiedZeroRetiresBothShelfAndControlEvidenceWithoutLosingPlaylists() = runTest {
        publish(hit("42"))
        assertTrue(detail("42").favorite)
        val selected = Actions(favorite = true, hasFavoriteControl = true, playlists = setOf("7"))
        assertTrue(detail("43") { selected }.favorite)
        publish(zero)
        assertEquals(false, cache.cached(owner, "42").favorite)
        assertEquals(selected.copy(favorite = false), cache.cached(owner, "43").actions)
        assertFalse(detail("42").favorite)
        assertFalse(detail("43").favorite)
        publish(hit("42"))
        assertTrue(detail("42").favorite)
    }

    @Test fun pagesAndUnverifiedEmptyResponsesNeverImplyRemoval() = runTest {
        publish(hit("42"))
        publish(hit("99"))
        publish(zero, 2)
        publish(shelfBody(3, 404, "missing"), 3)
        for (html in listOf(
            "$identity<div id=$list></div>",
            "$identity<div id=$list><div class=no-results></div></div>",
            "$identity<div id=$list></div><aside data-total=0></aside>",
            zero.removePrefix(identity), zero.replace("userId:19", "userId:20"),
            zero.replace("total=0", "total=2"), zero + zero,
            zero + "<a rel=next href=/other/>Next</a>",
            zero.replace("</div>", "<div class=item>Unknown</div></div>"),
            zero.replace("</div>", "<div class=unknown>Unknown</div></div>"),
        )) publish(html)
        assertTrue(detail("42").favorite)
        assertTrue(detail("99").favorite)
    }

    @Test fun requestOrderWinsEvenAtTheSameTime() = runTest {
        val oldZero = cache.beginShelf(owner)
        publish(hit("42"))
        detail("43") { Actions(favorite = true, hasFavoriteControl = true) }
        publish(zero, before = oldZero)
        assertTrue(detail("42").favorite)
        assertTrue(detail("43").favorite)
        val stale = cache.beginShelf(owner)
        val result = detail("44") {
            publish(zero)
            Actions(favorite = true, hasFavoriteControl = true)
        }
        assertFalse(result.favorite)
        assertTrue(runCatching { publish(hit("45"), before = stale) }.exceptionOrNull() is AccountError)
        assertNull(cache.cached(owner, "45").favorite)
    }

    @Test fun lateZeroCannotUndoWriteAndGraceUsesRequestStart() = runTest {
        val stale = cache.beginShelf(owner)
        cache.change(owner, "42", true, null) {}
        time = 29_999L
        val lagging = cache.beginShelf(owner)
        time = 30_000L
        assertTrue(runCatching { publish(zero, before = stale) }.exceptionOrNull() is AccountError)
        publish(zero, before = lagging)
        assertTrue(detail("42").favorite)
        publish(zero)
        assertFalse(detail("42").favorite)
    }

    @Test fun sameOwnerRenewalRejectsPriorZero() = runTest {
        val stale = cache.beginShelf(owner)
        cache.session(owner, renew = true)
        publish(hit("42"))
        assertTrue(runCatching { publish(zero, before = stale) }.exceptionOrNull() is AccountError)
        assertTrue(detail("42").favorite)
    }
}
