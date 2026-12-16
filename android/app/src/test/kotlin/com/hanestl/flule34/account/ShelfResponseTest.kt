package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ShelfResponseTest {
    private val card = """<div class="item thumb"><a href="/video/42/title/">title</a></div>"""
    private val favorites = "list_videos_my_favourite_videos_items"
    private val path = "/my/favourites/videos/"
    private fun read(html: String, page: Int = 1, code: Int = 200) =
        parseShelfPage(Site.R34, Shelf.FAVORITES, null, path, shelfBody(page, code, html))

    @Test fun onlyPagination404IsAnImplicitEnd() {
        assertTrue(read("not found", 2, 404).empty)
        assertThrows(AccountError::class.java) { read("", 1, 404) }
        for (page in 1..2) {
            assertThrows(AccountError::class.java) { read("  ", page) }
            assertThrows(AccountError::class.java) { read("<html>maintenance</html>", page) }
        }
    }

    @Test fun recommendationsAreNotFavoritesAndExplicitEmptyCanReplaceRows() {
        assertThrows(AccountError::class.java) { read("<html><aside>$card</aside></html>") }
        assertThrows(AccountError::class.java) { read("<div id=$favorites><div class=unknown>?</div></div>") }
        assertTrue(read("<div id=$favorites></div><aside>$card</aside>").empty)
        assertEquals("42", read("<div id=$favorites>$card</div>").videos.single().id)
    }

    @Test fun historyAllowsAsyncCardsAndHanimeUsesTheCorrectPane() {
        val async = pagePath(Site.R34, "", Shelf.HISTORY, 2, null, "latest")
        assertEquals("42", parseShelfPage(Site.R34, Shelf.HISTORY, null, async, card).videos.single().id)
        val html = "<div class=subscriptions-nav></div><div class=content-padding-new>unexpected</div>"
        assertTrue(parseShelfPage(Site.HANIME, Shelf.FOLLOWING, null, "/subscriptions", html).empty)
        assertThrows(AccountError::class.java) {
            parseShelfPage(Site.HANIME, Shelf.UPDATES, null, "/subscriptions", html)
        }
    }

    @Test fun unrelatedBlocksCannotPopulateDirectoriesOrUpdates() {
        val playlist = """<div class=item><a href="/playlists/42/name/">List</a></div>"""
        val member = """<div class=item><a href="/members/42/">Member</a></div>"""
        for ((shelf, fragment) in listOf(Shelf.UPDATES to card, Shelf.PLAYLISTS to playlist, Shelf.FOLLOWING to member)) {
            fun parse(n: Int, html: String) = parseShelfPage(Site.R34, shelf, null,
                pagePath(Site.R34, "", shelf, n, null, "latest"), html)
            for (n in 1..2) {
                assertThrows(AccountError::class.java) { parse(n, "<div id=other_items>$fragment</div>") }
                assertThrows(AccountError::class.java) { parse(n, "<header>site</header>$fragment") }
            }
            assertFalse(parse(2, fragment).empty)
            assertTrue(parse(2, "<div class=no-results></div>").empty)
        }
        assertThrows(AccountError::class.java) {
            parseShelfPage(Site.HANIME, Shelf.FOLLOWING, null, "/subscriptions", "<div class=no-data></div>")
        }
    }

    @Test fun malformedRefreshKeepsVisibleRowsUntilExplicitEmptyArrives() = runTest {
        var html = "<div id=$favorites>$card</div>"
        val pages = ShelfPages { read(html) }
        pages.load(1)
        html = "<html>temporarily unavailable</html>"
        assertTrue(runCatching { pages.load(1) }.exceptionOrNull() is AccountError)
        assertEquals("42", pages.content.videos.single().id)
        html = "<div id=$favorites></div>"
        pages.load(1)
        assertTrue(pages.content.empty && pages.end)
    }

    @Test fun partialPlaylistDirectoryReportsFailureAndRetryCompletesBothSites() = runTest {
        for (site in Site.entries) {
            val cache = ShelfCache()
            val key = ShelfKey(site, "fixture", Shelf.PLAYLISTS)
            fun page(n: Int) = Page(items = listOf(CollectionItem("$n", "list$n", "/$n/")))
            cache.preload(key) { page(1) }
            var offline = true
            val pages = ShelfPages(site, key, cache) { n ->
                if (offline) {
                    assertEquals(2, n)
                    throw IOException("offline")
                }
                if (n < 3) page(n) else Page()
            }
            assertTrue(runCatching { pages.revalidate() }.exceptionOrNull() is IOException)
            assertEquals(page(1), pages.content)
            assertTrue(pages.needsRead())
            offline = false
            pages.revalidate()
            assertEquals(listOf("1", "2"), pages.content.items.map { it.id })
            assertTrue(pages.end && !pages.needsRead())
        }
    }
}
