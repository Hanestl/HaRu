package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.feedUrl
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HanimeArtistPageTest {
    private fun artists(html: String) = AccountParser.subscriptions(Site.HANIME,
        Jsoup.parse("""<div class="subscriptions-nav">$html</div>""", Site.HANIME.base))

    @Test fun extractOnlyTrustedSearchInputsAndExplicitArtistIds() = runTest {
        val rows = artists("""
            <a href="/search?query=A%2BB+%26+C&amp;sort=最新上市&amp;genre=動畫&amp;page=7&amp;other=ignore#part">
                <div class="subscriptions-artist-card"><div class="card-mobile-title">Team</div></div>
            </a>
            <div class="subscriptions-artist-card"><a href="/search?query=Studio">
                <span class="card-mobile-title">Team</span></a></div>
            <div class="subscriptions-artist-card" data-id="9"><a href="https://example.org/search?query=NotMe">
                <span class="card-mobile-title">artist:9</span></a></div>
            <div class="subscriptions-artist-card"><input name="subscribe-artist-id" value="9">
                <span class="card-mobile-title">Team</span></div>
            <div class="subscriptions-artist-card"><a href="/watch?v=7&query=No">
                <span class="card-mobile-title">123</span></a></div>
        """)
        assertEquals(5, rows.size)
        assertEquals("url:${rows[0].path}", rows[0].id)
        assertFalse(rows[0].path.contains("ignore") || rows[0].path.contains("page=") || '#' in rows[0].path)
        assertEquals("/search?query=Studio", rows[1].path)
        assertEquals(listOf("name:artist:9", "artist:9", "name:123"), rows.drop(2).map { it.id })
        assertTrue(rows.drop(2).all { it.path.isEmpty() })
        val result = hanimeArtistPage(rows.first(), 2) { site, query, page, filters ->
            val url = feedUrl(site, query, page, filters)
            assertEquals("A+B & C", url.queryParameter("query"))
            assertEquals("2", url.queryParameter("page"))
            assertEquals("最新上市", url.queryParameter("sort"))
            assertEquals("動畫", url.queryParameter("genre"))
            FeedPage(listOf("Team", "Team Extra", "A+B & C").map { Video(site, it, "", "", author = it) })
        }
        assertEquals(listOf("Team", "A+B & C"), result.videos.map { it.id })
    }

    @Test fun endHintStopsPrefetchEvenWhenTheFinalPageIsFilteredOut() = runTest {
        val artist = CollectionItem("name:Studio", "Studio", "")
        for (author in listOf("Other", "Studio", "")) {
            val calls = mutableListOf<Int>()
            val pages = ShelfPages { n ->
                hanimeArtistPage(artist, n) { site, _, page, _ ->
                    calls += page
                    FeedPage(listOf(Video(site, "$page", "", "", author = if (page == 1) "Studio" else author)),
                        end = page == 2)
                }
            }
            pages.pageRead(1, PlaylistFilter()).invoke()
            assertEquals(listOf(1, 2), calls)
            assertTrue(pages.end)
            assertEquals(if (author == "Other") 1 else 2, pages.content.videos.size)
        }
    }

    @Test fun deletingOneOfTwoArtistsWithTheSamePathDoesNotRemoveTheOther() = runTest {
        for (path in listOf("", "/search?query=Team")) {
            val a = CollectionItem("artist:1", "A", path)
            val b = CollectionItem("artist:2", "B", path)
            val pages = ShelfPages { n -> if (n == 1) Page(items = listOf(a, b)) else Page() }
            pages.load(1)
            pages.subscriptionRemoved(a)
            assertEquals(listOf(b), pages.content.items)
            pages.refillSubscriptions()
            assertEquals(listOf(b), pages.content.items)
            assertTrue(pages.end)
        }
    }

    @Test fun distinguishFailedAppendsFromRefreshAndRefill() = runTest {
        val a = CollectionItem("name:A", "A", "")
        val pages = ShelfPages { n -> if (n == 1) Page(items = listOf(a)) else throw IOException() }
        pages.load(1)
        assertTrue(runCatching { pages.load(2) }.isFailure)
        assertTrue(pages.appending)
        pages.load(1)
        assertFalse(pages.appending)
        assertTrue(runCatching { pages.load(2) }.isFailure)
        pages.subscriptionRemoved(a)
        assertTrue(runCatching { pages.refillSubscriptions() }.isFailure)
        assertFalse(pages.appending)
        assertTrue(pages.needsSubscriptionRefill)
    }
}
