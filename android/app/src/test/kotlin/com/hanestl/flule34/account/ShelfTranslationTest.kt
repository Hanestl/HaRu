package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.translate.Entry
import com.hanestl.flule34.translate.Layer
import com.hanestl.flule34.translate.Term
import com.hanestl.flule34.translate.TranslationQuery
import com.hanestl.flule34.translate.ZH
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ShelfTranslationTest {
    private fun translated(video: Video) = Entry(Term(video.site.id, ZH, "title", video.id),
        user = Layer("星光", video.title))

    @Test fun originalAndTranslatedTitlesShareDurationRatingsAndStableSourceOrder() {
        val a = Video(Site.R34, "101", "Moon", "", duration = "2:00", rating = 90)
        val b = a.copy(id = "102", title = "星光之夜")
        val c = a.copy(id = "103", title = "Cloud", rating = 75)
        val d = a.copy(id = "104", title = "Rain", duration = "0:15")
        val otherSite = a.copy(site = Site.HANIME)
        val rows = listOf(b, a, c, d, otherSite)
        val filter = PlaylistFilter(query = "星光", minRating = 80, custom = DurationBounds(60, 240))
        val titles = TranslationQuery.from(listOf(a, b, c, d).map(::translated), ZH, filter.query)
        assertEquals(listOf(b, a), filter.select(rows, titles))
        assertEquals(listOf(b, a), filter.copy(order = PlaylistOrder.RATING).select(rows, titles))
        assertEquals(listOf(a, b), filter.copy(order = PlaylistOrder.TITLE).select(rows, titles))
        assertTrue(filter.hasEnoughMatches(rows, 2, titles))
        assertFalse(filter.hasEnoughMatches(rows, 3, titles))
        assertEquals(listOf(b), filter.select(rows))
        assertTrue(filter.queueComplete(end = false))
    }

    @Test fun bothSitesStopPageFillAtEightVisibleTranslatedVideos() = runTest {
        for (site in Site.entries) {
            val clips = (1..8).map { Video(site, it.toString(), "Night $it", "") }
            val filter = PlaylistFilter(query = "星光")
            val titles = TranslationQuery.from(clips.map(::translated), ZH, filter.query)
            val requested = mutableListOf<Int>()
            val pages = ShelfPages { n ->
                requested.add(n)
                when (n) {
                    1 -> Page(videos = listOf(Video(site, "9", "Day", "")) + clips.take(4))
                    2 -> Page(videos = clips.drop(4))
                    else -> error("Extra page requested despite eight matches")
                }
            }
            pages.pageRead(1, filter, titles)()
            assertEquals(listOf(1, 2), requested)
            assertEquals(clips, filter.select(pages.content.videos, titles))
            assertFalse(pages.end)
        }
    }

    @Test fun translatedSubscriptionCategoriesDoNotRenameOrMatchUnrelatedAuthors() {
        val category = CollectionItem("night", "Night", "/categories/night/")
        val member = CollectionItem("person", "Night", "/members/17/")
        val direct = CollectionItem("person2", "星光", "/members/18/")
        val items = listOf(direct, member, category)
        val entry = Entry(Term(Site.R34.id, ZH, "category", "night"), builtIn = "星光")
        val zh = TranslationQuery.from(listOf(entry), ZH, "星光")
        assertEquals(listOf(direct, category), visibleRuleSubscriptions(items, "星光", zh))
        val original = TranslationQuery.from(listOf(entry), ZH, "NIGHT")
        assertEquals(listOf(member, category), visibleRuleSubscriptions(items, "NIGHT", original))
    }
}
