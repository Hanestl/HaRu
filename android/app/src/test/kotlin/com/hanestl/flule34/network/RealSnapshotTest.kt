package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.feed.detailSearch
import com.hanestl.flule34.feed.searchMetadata
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RealSnapshotTest {
    private fun page(name: String, site: Site = Site.HANIME) =
        requireNotNull(javaClass.getResourceAsStream("/$name.html")).use { Jsoup.parse(it, "UTF-8", site.base) }

    private fun watch(id: String = "404990", fixture: String = "hanime_watch_snapshot") =
        parseDetail(Video(Site.HANIME, id, "Fallback", ""), page(fixture))

    @Test fun lazyCoversRemainUsablePastFirstRow() {
        val items = ruleVideos(page("rule34_latest_snapshot", Site.R34))
        assertTrue(items.size > 4)
        assertEquals("2.7K", items[2].views)
        assertEquals("13K", items.single { it.id == "4665750" }.views)
        assertTrue(items.all { it.thumbnail.startsWith("${Site.R34.base}/") })
    }

    @Test fun searchKeepsContainerTitle() {
        val items = hanimeVideos(page("hanime_search_snapshot"))
        assertEquals("114377", items.first().id)
        assertTrue(items.first().title.contains("中文字幕"))
        assertEquals("13:15", items.first().duration)
        assertEquals("11.8萬", items.first().views)
        assertEquals(100, items.first().rating)
        assertEquals(1, items.count { it.id == "114377" })
        assertEquals(59, items.size)
        assertTrue(items.all { it.thumbnail.substringBefore('?').endsWith("/${it.id}l.jpg") })
    }

    @Test fun genreCardsHaveTitlesAndCovers() {
        val items = hanimeVideos(page("hanime_genre_snapshot"))
        assertTrue(items.isNotEmpty())
        assertTrue(items.all { it.title.isNotBlank() && it.title != it.id && it.thumbnail.isNotBlank() })
    }

    @Test fun playlistAndRecommendationsAreSeparate() {
        val detail = watch()
        assertTrue(detail.video.title.isNotBlank() && detail.video.title != "Fallback")
        assertTrue(detail.tags.isNotEmpty())
        val expected = setOf("404990", "404989", "157878", "157877")
        assertEquals(expected, detail.series.map { it.id }.toSet())
        assertEquals(4, detail.series.size)
        assertEquals(listOf("16:14", "16:03", "16:17", "16:19"), detail.series.map { it.duration })
        assertEquals(listOf(98, 99, 99, 99), detail.series.map { it.rating })
        assertEquals(listOf("488.3萬", "500.4萬", "777.8萬", "732.2萬"), detail.series.map { it.views })
        val cards = page("hanime_watch_snapshot").selectFirst("#playlist-scroll")!!
        assertEquals(cards.select(".card-mobile-title").eachText(), detail.series.map { it.title })
        assertTrue(detail.series.all { it.thumbnail.substringBefore('?').endsWith("/${it.id}l.jpg") })
        assertTrue(detail.related.isNotEmpty())
        assertTrue(detail.related.none { it.id in expected })
    }

    @Test(expected = IOException::class) fun archiveDoesNotMatchAnotherVideo() {
        watch("404991")
    }

    @Test fun artistNavigationPreservesThePageQueryAndGenre() {
        val detail = watch()
        val requests = mutableListOf<okhttp3.HttpUrl>()
        detail.searchMetadata("model", detail.artists.single()) { kind, name ->
            val target = detailSearch(Site.HANIME, kind, name)
            requests.add(feedUrl(Site.HANIME, target.query, 1, target.filters.params()))
        }
        val request = requests.single()
        assertEquals(detail.artists.single(), request.queryParameter("query"))
        assertEquals("裏番", request.queryParameter("genre"))
        assertNull(request.queryParameter("brands[]"))
    }

    @Test fun newerPageIncludesSourcesAndRelatedCard() {
        val detail = watch("fixture", "hanime_watch_202608_fragment")
        assertEquals("Example Hanime", detail.video.title)
        assertEquals("Example Artist", detail.video.author)
        assertTrue(detail.tags.containsAll(listOf("3D", "MMD")))
        assertEquals(listOf("1080p", "720p"), detail.streams.map { it.quality })
        assertEquals("related-1", detail.related.single().id)
        assertEquals("https://media.example/related.jpg", detail.related.single().thumbnail)
    }
}
