package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.translate.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ReverseSearchTest {
    private fun video(site: Site, id: String, title: String = id) = Video(site, id, title, "")

    @Test fun sameTranslationInBothSitesPreservesOriginalTextAndOnlyEnrichesKnownIds() = runTest {
        val entries = Site.entries.flatMap { site ->
            listOf("1", "2").map { id ->
                Entry(Term(site.id, ZH, "title", id), user = Layer("蓝天", "Sky ${site.name}", slug = "sky"))
            }
        }
        val search = LocalSearch(CatalogIndex().apply { load(entries.associateBy { it.term }) }, Options(), "zh")
        for (site in Site.entries) {
            val listing = Listing(site, null, "蓝天", Filters(), "")
            val seen = mutableListOf<String>()
            val result = listing.loadFeedResult(1, { search.matchingTitles(site, it) }, ReverseSearchPages(),
                { search.directAliases(site, it) }) { origin, text, number, _ ->
                assertEquals(site, origin)
                assertEquals(1, number)
                seen += text
                FeedPage(if (text == "蓝天") listOf(video(site, "3")) else listOf(video(site, "1"), video(site, "4")))
            }
            assertEquals(listOf("蓝天", "Sky ${site.name}"), seen)
            assertEquals(setOf("1", "2", "3"), result.videos.map { it.id }.toSet())
            assertTrue(result.videos.all { it.site == site })
        }
    }

    @Test fun tagSearchDoesNotStopAtEmptyDirectOrRepeatedAlternativePage() = runTest {
        val listing = Listing(Site.R34, null, "北星", Filters().set("minRating", "70"), "")
        val timeline = Timeline()
        val requests = mutableListOf<Pair<String, Int>>()
        repeat(3) {
            timeline.loadPage(timeline.next, fill = false) { page ->
                listing.loadFeedResult(page, { emptyList() }, timeline.reverseSearch, {
                    check(page == 1)
                    listOf("North Star", "North_Star", "Other", "Third")
                }) { site, text, number, params ->
                    requests += text to number
                    assertEquals("70", params["minRating"])
                    when {
                        text == listing.query -> FeedPage(emptyList())
                        text == "Other" -> FeedPage(listOf(video(site, "1")))
                        number == 1 -> FeedPage(emptyList(), setOf("filtered"))
                        number == 2 -> FeedPage(listOf(video(site, "1"), video(site, "2")))
                        else -> FeedPage(emptyList())
                    }
                }
            }
        }
        assertEquals(listOf("北星" to 1, "North Star" to 1, "Other" to 1, "North Star" to 2,
            "Other" to 2, "North Star" to 3), requests)
        assertEquals(listOf("1", "2"), timeline.videos.map { it.id })
        assertFalse(timeline.more)
        assertEquals(0, timeline.failed)
    }

    @Test fun hanimeLabelsSendNativeTagsOrGenreAlongsideTheOriginal() = runTest {
        val filters = Filters().set("tags[]", "天使").set("sort", "最新上傳")
        val listing = Listing(Site.HANIME, null, "女战士", filters, "")
        val calls = mutableListOf<SearchSource>()
        val result = listing.loadFeedResult(1, { emptyList() }, ReverseSearchPages(), { listOf("Female Warrior") }) { site, text, _, params ->
            calls += SearchSource(text, params)
            FeedPage(if (text.isBlank()) listOf(video(site, "8")) else emptyList())
        }
        assertEquals(listOf(SearchSource("女战士", filters.params()),
            SearchSource("", filters.set("tags[]", "天使|女戰士").params())), calls)
        assertEquals("8", result.videos.single().id)
        assertEquals("天使", listing.filters.fields["tags[]"])
        assertEquals("3DCG", listing.copy(query = "3D动画").aliasSources(emptyList()).single().params["genre"])
        assertTrue(listing.copy(query = "3D动画", filters = filters.set("genre", "MMD")).aliasSources(emptyList()).isEmpty())
    }

    @Test fun verifiedLastPageStopsOnlyTheFinishedArtistOrAlias() = runTest {
        val list = Listing(Site.HANIME, null, "Studio", Filters(), "")
        val timeline = Timeline()
        val calls = mutableListOf<String>()
        timeline.loadPage(1, true) { n ->
            list.loadFeedResult(n, { emptyList() }, timeline.reverseSearch, { listOf("Alternate") }) { site, q, p, _ ->
                calls += "$q:$p"
                FeedPage(listOf(video(site, "$q:$p")), end = q == "Studio" || p == 2)
            }
        }
        assertEquals(listOf("Studio:1", "Alternate:1", "Alternate:2"), calls)
        assertEquals(calls, timeline.videos.map { it.id })
        assertFalse(timeline.more)
    }

    @Test fun exactRuleAliasesShareLookupAndKeepIdsAcrossPages() = runTest {
        val context = SearchResults()
        val filters = Filters().toggle(Entity("tag", "11", "Spring"))
        val listing = Listing(Site.R34, null, "日食", filters, "")
        val pages = ReverseSearchPages()
        var lookups = 0
        val lookup: suspend (String, String) -> List<DiscoveryItem> = { text, kind ->
            lookups++
            listOf(DiscoveryItem("24", text, "/tags/24/", kind))
        }
        context.lookup("Eclipse", "tag", lookup)
        val ids = mutableListOf<String?>()
        for (number in 1..2) {
            listing.loadFeedResult(number, { emptyList() }, pages, { listOf("Eclipse") },
                { context.lookup(it, "tag", lookup).single() }) { site, text, page, params ->
                ids += params["tag_ids"]
                FeedPage(if (text.isEmpty()) listOf(video(site, page.toString())) else emptyList())
            }
        }
        assertEquals(1, lookups)
        assertEquals(listOf("all,11", "all,11,24", "all,11,24"), ids)
        assertEquals("all,11", filters.params()["tag_ids"])
    }

    @Test fun unavailableOptionalAliasDoesNotBlockAnotherExactAlias() = runTest {
        val listing = Listing(Site.R34, null, "文件", Filters(), "")
        val rows = listing.loadFeedResult(1, { emptyList() }, ReverseSearchPages(),
            { listOf("Missing", "Found") }) { site, text, _, _ ->
            when (text) {
                "Missing" -> throw java.io.IOException("offline")
                "Found" -> FeedPage(listOf(video(site, "1")))
                else -> FeedPage(emptyList())
            }
        }
        assertEquals("1", rows.videos.single().id)
    }

    @Test fun directFailureOrRateLimitDoesNotConsumeTheRequestedPage() = runTest {
        val listing = Listing(Site.R34, null, "北星", Filters(), "")
        val timeline = Timeline()
        val requests = mutableListOf<Pair<String, Int>>()
        var retry = false
        val load: suspend (Int) -> FeedPage = { page ->
            listing.loadFeedResult(page, { emptyList() }, timeline.reverseSearch, { listOf("North") }) { site, text, n, _ ->
                requests += text to n
                if (!retry && n == 2 && text == "North") throw HttpFailure(429)
                FeedPage(listOf(video(site, "$text$n")))
            }
        }
        timeline.loadPage(1, false, load)
        timeline.loadPage(2, false, load)
        assertEquals(2, timeline.failed)
        assertEquals(2, timeline.next)
        retry = true
        timeline.loadPage(2, false, load)
        assertEquals(listOf("北星1", "North1", "北星2", "North2"), timeline.videos.map { it.id })
        assertEquals(2, requests.count { it == "North" to 2 })
    }

    @Test fun scopedSuggestionsNeverLeakAcrossKindsOrSwallowCancellation() = runTest {
        val item = DiscoveryItem("7", "North", "/categories/north/", "category")
        val rows = translatedSuggestions("北", "category", listOf("North", "north")) { text, kind ->
            assertEquals("North", text)
            assertEquals(item.kind, kind)
            listOf(item, item.copy(path = "/categories/other/"), item.copy(kind = "tag"))
        }
        assertEquals(listOf(item), rows)
        assertEquals(item, resolveLocalTag(Site.R34, "North", "category") { rows })
        try {
            translatedSuggestions("北星", "tag", listOf("North")) { _, _ -> throw CancellationException() }
            fail("Cancelled search must stop")
        } catch (_: CancellationException) { /* expected */ }
    }
}
