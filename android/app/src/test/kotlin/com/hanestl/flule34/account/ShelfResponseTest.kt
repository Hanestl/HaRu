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

    @Test fun ownedPlaylistFollowsTheMemberPagerAndIgnoresUnrelatedCards() {
        val list = CollectionItem("77", "Demo", "/my/playlists/77/", videoCount = 16)
        fun page(n: Int, html: String): Page {
            val url = pagePath(Site.R34, "1", Shelf.PLAYLISTS, n, list, "latest")
            assertEquals(list.path + if (n == 1) "" else "?from_my_fav_videos=$n", url)
            return parseShelfPage(Site.R34, Shelf.PLAYLISTS, list, url, html)
        }
        fun rows(ids: IntRange) = "<div id=$favorites>" + ids.joinToString("") {
            "<div class='item ma-prow'><a href='/video/$it/sample/'>Sample</a></div>"
        } + "</div>" + card
        val first = page(1, rows(1..12))
        val all = first.append(page(2, rows(13..16)))
        assertEquals((1..16).map { it.toString() }, all.videos.map { it.id })
        assertEquals(all, all.append(page(3, rows(13..16))))
        val empty = "<div class='fs-empty ma-empty'>This playlist is empty</div>"
        assertTrue(page(1, "<div id=list_videos_my_favourite_videos>$empty</div>$card").empty)
        assertThrows(AccountError::class.java) { page(1, empty + card) }
        assertThrows(AccountError::class.java) { page(2, "<div id=list_videos_my_favourite_videos>$card</div>") }
    }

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

    private fun hanime(shelf: Shelf, html: String, page: Int = 1): Page {
        val child = if (shelf == Shelf.PLAYLISTS) CollectionItem("sample", "List", "/playlist?list=sample") else null
        val path = pagePath(Site.HANIME, "7", shelf, page, child, "latest")
        return parseShelfPage(Site.HANIME, shelf, child, path, html)
    }

    private val tabs = listOf(Shelf.LIKES, Shelf.SAVED, Shelf.HISTORY)
    private fun tabRow(id: String) = """<div class="user-tab-item-wrapper"><a href="/watch?v=$id">
        <img src="/$id.jpg"><span class="title">Video $id</span></a></div>"""
    private val suggestion = """<div class="video-item-container"><a href="/watch?v=other">Other</a></div>"""

    @Test fun hanimeTabsKeepEveryRowWithoutPickingUpAdjacentVideos() {
        val rows = "<div class=horizontal-row>${tabRow("a")}$suggestion${tabRow("b")}${tabRow("a")}</div>"
        for (shelf in tabs) {
            val videos = hanime(shelf, "<aside>${tabRow("sidebar")}</aside>$rows$suggestion", 2).videos
            assertEquals(listOf("a", "b"), videos.map { it.id })
            assertEquals("Video a", videos.first().title)
            assertEquals("${Site.HANIME.base}/a.jpg", videos.first().thumbnail)
            assertTrue(hanime(shelf, "<div class=horizontal-row><div class=no-videos></div></div>$suggestion").empty)
        }
    }

    @Test fun hanimePlaylistPreservesSplitLinksAndIgnoresTheRelatedPane() {
        val card = """<div class="playlist-video-card video-item-container">
            <a href="/watch?v=one"><img data-src="/one.jpg"></a>
            <h4 class="video-title"><a href="/watch?v=one">One</a></h4></div>"""
        val html = "<div id=related-tabcontent>${card.replace("one", "other")}</div>" +
            "<div class=playlist-videos-wrapper>$card$suggestion</div>"
        val video = hanime(Shelf.PLAYLISTS, html).videos.single()
        assertEquals("one", video.id)
        assertEquals("One", video.title)
        assertEquals("${Site.HANIME.base}/one.jpg", video.thumbnail)
        assertTrue(hanime(Shelf.PLAYLISTS, "<div class=playlist-videos-wrapper></div>$suggestion").empty)
    }

    @Test fun hanimeListBoundariesTakePrecedenceOverMatchingCardsElsewhere() {
        val single = tabRow("single").replace("user-tab-item-wrapper", "horizontal-row user-tab-item-wrapper")
        assertEquals("single", hanime(Shelf.HISTORY, single).videos.single().id)
        val tab = "<div class=horizontal-row>${tabRow("inside")}</div>${tabRow("outside")}"
        assertEquals("inside", hanime(Shelf.LIKES, tab).videos.single().id)
        val playlist = "<div class=playlist-videos-wrapper>$suggestion</div>" +
            "<div class=playlist-video-card><a href=/watch?v=outside>Outside</a></div>"
        assertEquals("other", hanime(Shelf.PLAYLISTS, playlist).videos.single().id)
        assertThrows(AccountError::class.java) {
            hanime(Shelf.HISTORY, "<div class=content-padding-new><aside>$suggestion</aside></div>")
        }
        assertThrows(AccountError::class.java) { hanime(Shelf.SAVED, "$tab$tab") }
    }

    @Test fun hanimeWrongPagesCannotReplaceShelfVideos() {
        for (name in listOf("hanime_watch_202608_fragment", "hanime_watch_snapshot", "hanime_search_snapshot")) {
            val html = requireNotNull(javaClass.getResourceAsStream("/$name.html")).bufferedReader().use { it.readText() }
            for (shelf in listOf(Shelf.LIKES, Shelf.PLAYLISTS)) {
                assertThrows("$name / $shelf", AccountError::class.java) { hanime(shelf, html) }
            }
        }
    }

    @Test fun hanimeAmbiguousRefreshKeepsRowsUntilScopedEmptyArrives() = runTest {
        var html = tabRow("kept")
        val pages = ShelfPages { hanime(Shelf.SAVED, html) }
        pages.load(1)
        for (invalid in listOf(suggestion, "<aside>$suggestion</aside>",
            "<div class=user-tab-item-wrapper>unknown</div><div class=no-results></div>")) {
            html = invalid
            assertTrue(runCatching { pages.load(1) }.exceptionOrNull() is AccountError)
            assertEquals("kept", pages.content.videos.single().id)
            assertFalse(pages.end)
        }
        html = "<div class=horizontal-row>沒有影片</div><aside>$suggestion</aside>"
        pages.load(1)
        assertTrue(pages.content.empty && pages.end)
    }

    @Test fun hanimeEmptyDirectoryWorksForShelfAndPickerButNotAnAmbiguousPage() = runTest {
        val empty = "<div class=horizontal-row>  </div>"
        val card = "<div class=user-tab-item-wrapper><a href=/playlist?list=a></a><div class=title>List</div></div>"
        val chrome = "<header>Navigation</header><nav>Tabs</nav>"
        for (mode in listOf(Site.HANIME, null)) {
            var contents = "<div class=horizontal-row>$card</div>"
            val pages = ShelfPages(playlistSite = mode) { page ->
                val path = pagePath(Site.HANIME, "7", Shelf.PLAYLISTS, page, null, "latest")
                parseShelfPage(Site.HANIME, Shelf.PLAYLISTS, null, path, chrome + if (page == 1) contents else empty)
            }
            pages.load(1)
            for (unknown in listOf("", "<aside>$empty</aside>", "$empty$empty", "$empty$card",
                "<div class=horizontal-row><i>Unknown</i></div>", "<div class=search-rows-wrapper>$empty</div>",
                "$empty<a rel=next>Next</a>")) {
                contents = unknown
                assertTrue(runCatching { pages.load(1) }.exceptionOrNull() is AccountError)
                assertEquals("a", pages.content.items.single().id)
            }
            contents = empty
            pages.load(1)
            assertTrue(pages.end && pages.content.empty)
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
