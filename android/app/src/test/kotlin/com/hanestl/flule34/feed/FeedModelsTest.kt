package com.hanestl.flule34.feed

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.UnrecognizedFeed
import com.hanestl.flule34.network.feedUrl
import com.hanestl.flule34.network.parseDetail
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.util.Calendar
import java.util.GregorianCalendar
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class FeedModelsTest {
    @Test fun channelCollectionSortKeepsThePathAndIsolatedTimeline() {
        val item = com.hanestl.flule34.network.DiscoveryItem("7", "Sample", "/channels/sample/", "channel")
        val state = FeedState()
        state.open(item)
        fun listing() = Listing(Site.R34, null, "", state.collectionFilters, item.path)
        assertEquals("post_date", listing().params()["sort_by"])
        val latest = state.timeline(listing())
        for (key in listOf("post_date", "video_viewed", "rating", "duration", "pseudo_rand")) {
            state.open(item, Filters().set("sort_by", key).set("flag1", "15"))
            val request = com.hanestl.flule34.network.feedUrl(Site.R34, "", 2, listing().params())
            assertEquals("/channels/sample/2/", request.encodedPath)
            assertEquals(setOf("sort_by"), request.queryParameterNames)
            assertEquals(key, request.queryParameter("sort_by"))
            if (key != "post_date") assertNotSame(latest, state.timeline(listing()))
        }
        state.open(item, Filters().set("sort_by", "relevance"))
        assertSame(latest, state.timeline(listing()))
        state.open(item.copy(kind = "tag", path = "/tags/sample/"))
        assertEquals(2, state.collectionFilters.count)
        assertEquals("tag", state.collectionFilters.entities.single().kind)
    }

    @Test fun ordinaryCollectionRemovalChangesTheActualRequestAndKeepsSearchIndependent() {
        val state = FeedState().apply { search = true; commitSearch("Previous") }
        for (kind in listOf("tag", "model", "category")) {
            val item = com.hanestl.flule34.network.DiscoveryItem("7", "Sample", "/items/sample/", kind)
            state.open(item)
            val initial = state.collectionListing(Site.R34)
            assertEquals(mapOf("sort_by" to "post_date", "${kind}_ids" to "all,7"), initial.params())
            val url = com.hanestl.flule34.network.feedUrl(Site.R34, "", 2, initial.params())
            assertEquals("/search/", url.encodedPath)
            assertEquals("all,7", url.queryParameter("${kind}_ids"))
            assertEquals("2", url.queryParameter("from_videos"))
            val entity = state.collectionFilters.entities.single()
            state.collectionFilters = state.collectionFilters.toggle(entity).set("sort_by", "rating")
            assertEquals(mapOf("sort_by" to "rating"), state.collectionListing(Site.R34).params())
            state.clearCollectionConditions()
            assertEquals(mapOf("sort_by" to "post_date"), state.collectionListing(Site.R34).params())
            state.collectionFilters = Filters()
            assertEquals(mapOf("sort_by" to "post_date"), state.collectionListing(Site.R34).params())
            state.back()
            assertEquals("Previous", state.query)
        }
    }

    @Test fun rankingCollectionsKeepDedicatedPathsWithoutSyntheticTagFilters() {
        val state = FeedState()
        for ((path, sort) in mapOf("/most-popular/" to "video_viewed", "/top-rated/" to "rating")) {
            state.open(com.hanestl.flule34.network.DiscoveryItem("rank", "Rank", path, "tag"), Filters().set("sort_by", sort))
            assertEquals(mapOf("path" to path, "sort_by" to sort), state.collectionListing(Site.R34).params())
        }
    }

    @Test fun channelFilteringKeepsTheCompletePageUntilVerificationChanges() {
        val cache = DirectoryCache()
        val page = cache.get("channel", "", 0)
        val items = listOf("Alpha", "Beta").map { com.hanestl.flule34.network.DiscoveryItem(it, it, "/$it/", "channel") }
        page.accept(1, items, paged = false)
        assertSame(page, cache.get("channel", " ALp ", 0))
        assertEquals(listOf(items.first()), page.visible(" ALp "))
        assertTrue(page.visible("missing").isEmpty())
        assertEquals(items, page.visible(""))
        assertFalse(page.more)
        assertNotSame(page, cache.get("channel", "", 1))
    }

    @Test fun directoryRefreshRestartsAtPageOneEvenAfterReachingTheEnd() {
        val data = DirectoryPage()
        val item = com.hanestl.flule34.network.DiscoveryItem("1", "Sample", "/sample/", "model")
        data.accept(1, listOf(item), true)
        data.accept(2, emptyList(), true)
        assertFalse(data.more)
        data.restart()
        assertTrue(data.results.isEmpty())
        assertEquals(1, data.page)
        assertTrue(data.more)
        data.accept(1, listOf(item), true)
        assertEquals(2, data.page)
        assertTrue(data.more)
        assertEquals(listOf(item), data.results)
    }

    @Test fun directorySearchDoesNotReplaceBrowsePagesAndRefreshReplacesThem() {
        val cache = DirectoryCache()
        val page = cache.get("model", "", 0)
        val row = com.hanestl.flule34.network.DiscoveryItem("1", "Alpha", "/a/", "model")
        val next = row.copy(id = "2", path = "/b/")
        page.accept(1, listOf(row), true)
        page.accept(2, listOf(row.copy(path = "/alias/"), row.copy(id = "9"), next), true)
        assertEquals(listOf(row, next), page.results)
        val search = cache.get("model", "Sample", 0)
        assertNotSame(page, search)
        assertSame(search, cache.get("model", "Sample", 0))
        assertSame(page, cache.get("model", "", 0))
        assertEquals(3, page.page)
        page.accept(3, listOf(next), true)
        assertFalse(page.more)
        page.accept(1, listOf(next), true)
        assertEquals(listOf(next), page.results)
        assertEquals(2, page.page)
        assertTrue(page.more)
    }

    @Test fun hanimeWatchTagClickKeepsTagGenreAndDisplayCount() {
        val site = Site.HANIME
        val page = requireNotNull(javaClass.getResourceAsStream("/hanime_watch_snapshot.html")).use {
            Jsoup.parse(it, "UTF-8", site.base)
        }
        val detail = parseDetail(Video(site, "404990", "", ""), page)
        assertEquals("裏番", detail.hanimeArtistSearches["あんてきぬすっ"]?.genre)
        assertTrue("偶像" in detail.tags)
        assertFalse("偶像" in detail.categories)
        assertEquals(6, detail.tagCounts["偶像"])
        val requests = mutableListOf<okhttp3.HttpUrl>()
        detail.searchMetadata("tag", "偶像") { kind, name ->
            val target = detailSearch(site, kind, name)
            requests.add(feedUrl(site, target.query, 1, target.filters.params()))
        }
        val request = requests.single()
        assertEquals(listOf("偶像"), request.queryParameterValues("tags[]"))
        assertEquals("裏番", request.queryParameter("genre"))
        assertEquals("", request.queryParameter("query"))
    }

    @Test fun artistDetailUsesTheSameSearchLinkAsSubscriptionsAndAcceptsOldRoutes() {
        val site = Site.HANIME
        fun target(href: String): DetailSearch {
            val doc = Jsoup.parse("""<a href="$href"><span id="video-artist-name">Team</span></a>""", site.base)
            val detail = parseDetail(Video(site, "1", "", ""), doc)
            lateinit var result: DetailSearch
            detail.searchMetadata("model", "Team") { kind, name -> result = detailSearch(site, kind, name) }
            return result
        }
        val artist = target("/search?query=A%2BB&amp;genre=動畫&amp;sort=最新上市")
        assertEquals("A+B", artist.query)
        assertEquals(mapOf("genre" to "動畫", "sort" to "最新上市"), artist.filters.params())
        assertEquals(DetailSearch("Team"), target("https://example.org/search?query=NotTeam"))
        assertEquals(DetailSearch("Team"), detailSearch(site, "hanime-artist", """["Team", ""]"""))
    }

    @org.junit.Test fun detailSearchSeparatesHanimeGenreBrandAndText() {
        val site = com.hanestl.flule34.Site.HANIME
        val value = "Sample / A&B"
        val category = detailSearch(site, "category", value)
        val artist = detailSearch(site, "model", value)
        val tag = detailSearch(site, "tag", value)
        org.junit.Assert.assertEquals("", category.query)
        org.junit.Assert.assertEquals(mapOf("genre" to value), category.filters.params())
        org.junit.Assert.assertEquals("", artist.query)
        org.junit.Assert.assertEquals(mapOf("brands[]" to value), artist.filters.params())
        org.junit.Assert.assertEquals(value, tag.query)
        org.junit.Assert.assertTrue(tag.filters.params().isEmpty())
    }

    @org.junit.Test fun detailSearchKeepsRuleSearchIndependentOfHanimeFilters() {
        for (kind in listOf("category", "model", "tag")) {
            val target = detailSearch(com.hanestl.flule34.Site.R34, kind, " Sample ")
            org.junit.Assert.assertEquals("Sample", target.query)
            org.junit.Assert.assertTrue(target.filters.params().isEmpty())
        }
    }

    private val video = Video(Site.R34, "1", "Title", "https://example.org/video/1/sample-video/?x=1")

    private val search = Listing(Site.R34, null, "Translated", Filters(), "")

    @Test fun confirmingFiltersSubmitsFirstOrEditedTextOnBothSites() {
        for (site in Site.entries) for (previous in listOf("", "A")) {
            val state = FeedState().apply { search = true; changeSearchSite(site) }
            if (previous.isNotEmpty()) {
                assertTrue(state.commitSearch(previous))
                state.scope = if (site == Site.R34) "tag" else "video"
            }
            val oldResults = state.searchResults
            val oldTimeline = state.searchTimeline.apply { next = 4 }
            state.input = " B "
            state.typing = true
            val (field, value) = if (site == Site.HANIME) "genre" to "裏番" else "flag1" to "2109"
            val history = state.confirmSearchFilters(Filters().set(field, value))
            assertEquals("B", history)
            assertEquals("B", state.input)
            assertEquals("B", state.query)
            assertTrue(state.hasResults && !state.typing)
            assertEquals("", state.scope)
            assertNotSame(oldResults, state.searchResults)
            assertNotSame(oldTimeline, state.searchTimeline)
            assertEquals(1, state.searchTimeline.next)
            val request = feedUrl(site, state.query, state.searchTimeline.next, state.searchFilters.params())
            assertEquals("B", if (site == Site.HANIME) request.queryParameter("query") else request.pathSegments[1])
            assertEquals(value, request.queryParameter(field))
        }
    }

    @Test fun confirmingUnchangedTextPreservesScopeAndClearingTextDropsOldQuery() {
        val state = FeedState().apply { search = true; commitSearch("A"); scope = "video" }
        val suggestions = state.searchResults
        val filters = Filters().set("genre", "裏番")
        state.input = " A "
        assertNull(state.confirmSearchFilters(filters))
        assertEquals("video", state.scope)
        assertSame(suggestions, state.searchResults)
        state.input = " "
        assertNull(state.confirmSearchFilters(filters))
        assertEquals("", state.query)
        assertEquals("", state.scope)
        assertTrue(state.hasResults && !state.typing)
        state.commitSearch("A")
        state.input = ""
        assertNull(state.confirmSearchFilters(Filters()))
        assertTrue(!state.hasResults && state.typing)
    }

    @Test fun applyingVideoFiltersLeavesSuggestionTabsAndKeepsTheirCachedResults() {
        for (section in listOf("tag", "category", "model")) {
            val state = FeedState().apply { search = true; commitSearch("Sample"); scope = section }
            val suggestions = state.searchResults
            state.searchTimeline.next = 4
            val chosen = Filters().set("duration_from", "60")
            assertNull(state.confirmSearchFilters(chosen))
            assertEquals("video", state.scope)
            assertEquals(chosen, state.searchFilters)
            assertEquals(1, state.searchTimeline.next)
            assertSame(suggestions, state.searchResults)
            state.scope = section
            state.applySearchFilters(Filters())
            assertEquals("video", state.scope)
        }
    }

    @Test fun returningFromLocalTagRestoresCommittedTextAndResults() {
        val state = FeedState().apply { search = true; commitSearch("A"); scope = "tag" }
        val results = state.searchTimeline.apply { next = 5 }
        state.input = "B"
        val item = com.hanestl.flule34.network.DiscoveryItem("7", "Original", "/tags/original/", "tag")
        state.openLocalTag(item)
        assertEquals(item, state.collection)
        assertEquals("A", state.input)
        state.back()
        assertNull(state.collection)
        assertEquals("A", state.input)
        assertEquals("A", state.query)
        assertEquals("tag", state.scope)
        assertSame(results, state.searchTimeline)
        assertEquals(5, results.next)
    }

    @Test fun removingAFilterWhileEditingKeepsBackOnTheCommittedSearch() {
        val state = FeedState().apply {
            search = true
            commitSearch("A")
            applySearchFilters(Filters().set("duration_to", "60"))
            input = "B"
            typing = true
        }
        state.applySearchFilters(Filters())
        val results = state.searchTimeline.apply { next = 3 }
        assertEquals("B", state.input)
        assertEquals("A", state.query)
        state.back()
        assertTrue(state.search)
        assertFalse(state.typing)
        assertEquals("A", state.input)
        assertSame(results, state.searchTimeline)
        assertEquals(3, results.next)
    }

    @Test fun removingTheLastFilterWithoutAQueryReturnsToTheDraft() {
        val state = FeedState().apply {
            search = true
            applySearchFilters(Filters().set("duration_to", "60").set("duration_from", "30"))
            input = "Draft"
            typing = true
        }
        state.applySearchFilters(Filters().set("duration_to", "60"))
        state.back()
        assertTrue(state.search && state.hasResults && !state.typing)
        assertEquals("", state.input)
        state.input = "Draft"
        state.typing = true
        state.applySearchFilters(Filters())
        assertTrue(state.search && !state.hasResults && state.typing)
        assertEquals("Draft", state.input)
        assertEquals("", state.query)
    }

    @Test fun submittingAgainOrChangingFiltersStartsAtTheFirstVideoPage() {
        val state = FeedState().apply { search = true }
        assertTrue(state.commitSearch("Sample"))
        val original = state.searchTimeline.apply { videos = listOf(video); next = 4 }
        val suggestions = state.searchResults
        state.input = "Draft"
        state.typing = true
        state.scope = "video"
        state.applySearchFilters(Filters().set("flag1", "2109"))
        assertEquals("Sample", state.query)
        assertEquals("Draft", state.input)
        assertEquals("video", state.scope)
        assertSame(suggestions, state.searchResults)
        assertNotSame(original, state.searchTimeline)
        val filtered = state.searchTimeline.apply { next = 3 }
        state.applySearchFilters(Filters())
        assertNotSame(filtered, state.searchTimeline)
        assertNotSame(original, state.searchTimeline)
        assertTrue(state.searchTimeline.videos.isEmpty())
        assertEquals(1, state.searchTimeline.next)
        val cleared = state.searchTimeline
        assertFalse(state.commitSearch(" "))
        assertSame(cleared, state.searchTimeline)
        assertTrue(state.commitSearch("Sample"))
        assertNotSame(cleared, state.searchTimeline)
        assertEquals("", state.scope)
    }

    @Test fun channelFilterStaysLocalAcrossDirectoryNavigation() {
        val state = FeedState().apply { discovery = true; selectDirectory("channel"); directoryText = "North" }
        state.selectDirectory("channel")
        assertEquals("North", state.directoryText)
        state.open(com.hanestl.flule34.network.DiscoveryItem("7", "North", "/channels/north/", "channel"))
        state.back()
        assertEquals("North", state.directoryText)
        state.ranking = RankingRoute.Menu
        state.back()
        assertEquals("North", state.directoryText)
        state.selectDirectory("tag")
        assertEquals("", state.directoryText)
        state.directoryText = "Sample"
        state.selectDirectory("category")
        assertEquals("", state.directoryText)
        state.directoryText = "Draft"
        state.back()
        assertFalse(state.discovery)
        assertEquals("", state.directoryText)
    }

    @Test fun directorySearchReturnsThroughItsParentWithoutLeakingIntoHomeSearch() {
        val state = FeedState().apply { discovery = true; directoryText = "Sample"; index = 3 }
        val scroll = state.hanDirectoryScroll
        state.openDirectorySearch("genre", "Sample")
        assertTrue(state.search && !state.discovery && state.hasResults && !state.typing)
        assertEquals(mapOf("genre" to "Sample"), state.searchFilters.params())
        state.changeSearchSite(Site.R34)
        assertTrue(state.commitSearch("Other"))
        state.typing = true
        state.input = "Draft"
        state.back()
        assertTrue(state.search && !state.discovery)
        assertEquals("Other", state.input)
        state.back()
        assertTrue(state.discovery && !state.search && !state.hasResults)
        assertNull(state.searchSite)
        assertEquals("Sample", state.directoryText)
        assertSame(scroll, state.hanDirectoryScroll)
        state.back()
        assertFalse(state.discovery)
        assertEquals(3, state.index)
        state.search = true
        state.commitSearch("Home")
        state.back()
        assertFalse(state.discovery || state.search)
    }

    @Test fun backingOutOfDraftAndCollectionPreservesSearchButSwitchingSiteResetsIt() {
        val state = FeedState().apply { search = true; commitSearch("Sample") }
        val results = state.searchTimeline.apply { next = 5 }
        val item = com.hanestl.flule34.network.DiscoveryItem("7", "Sample", "/tags/sample/", "tag")
        state.open(item)
        state.back()
        assertSame(results, state.searchTimeline)
        state.typing = true
        state.input = "Draft"
        state.back()
        assertSame(results, state.searchTimeline)
        assertEquals(5, state.searchTimeline.next)
        state.changeSearchSite(Site.HANIME)
        assertNotSame(results, state.searchTimeline)
        assertEquals(1, state.searchTimeline.next)
        assertEquals("Sample", state.query)
        state.changeSearchSite(Site.R34)
        assertNotSame(results, state.searchTimeline)
    }

    @Test fun reverseQueriesShareTwoSlotsAcrossSearchesAndPreserveOrder() = runTest {
        val matches = (1..6).map { video.copy(id = "$it", title = "Original $it") }
        var active = 0
        var peak = 0
        var calls = 0
        val searches = List(2) { index ->
            async {
                val listing = search.copy(query = "Translated $index")
                listing.loadFeedPage(1, { matches }) { _, text, _, _ ->
                    if (text == listing.query) return@loadFeedPage emptyList()
                    val match = matches.single { it.title == text }
                    calls++
                    active++
                    peak = maxOf(peak, active)
                    try {
                        delay(10L - match.id.toLong())
                        listOf(match.copy(views = "fresh"))
                    } finally {
                        active--
                    }
                }
            }
        }
        for (task in searches) assertEquals(matches.map { it.copy(views = "fresh") }, task.await())
        assertEquals(12, calls)
        assertEquals(2, peak)
        assertEquals(0, active)
    }

    @Test fun localTitleCannotHideUnrecognizedSearchRefresh() = runTest {
        val timeline = Timeline()
        timeline.acceptIdlePage(listOf(video))
        timeline.loadPage(1) { page ->
            search.loadFeedResult(page, { listOf(video) }) { _, _, _, _ -> throw UnrecognizedFeed(Site.R34) }
        }
        assertEquals(1, timeline.failed)
        assertEquals(listOf(video), timeline.videos)
    }

    @Test fun translatedFallbackNeverConsumesTheFailedDirectPage() = runTest {
        for (refresh in listOf(false, true)) {
            val timeline = Timeline()
            val previous = video.copy(id = "previous")
            if (refresh) timeline.acceptIdlePage(listOf(previous))
            val direct = mutableListOf<Int>()
            val fetch: suspend (Int) -> FeedPage = { page ->
                search.loadFeedResult(page, { listOf(video) }) { _, text, n, _ ->
                    if (text != search.query) FeedPage(emptyList()) else {
                        direct.add(n)
                        if (direct.size == 1) throw java.net.SocketTimeoutException()
                        FeedPage(if (n == 1) listOf(video.copy(id = "first")) else emptyList())
                    }
                }
            }
            timeline.loadPage(1, fetch)
            assertEquals(listOf(1), direct)
            assertEquals(1, timeline.failed)
            assertEquals(listOf(if (refresh) previous else video), timeline.videos)
            timeline.request(false)
            assertTrue(timeline.refresh)
            timeline.loadPage(1, fetch)
            assertEquals(listOf(1, 1, 2), direct)
            assertEquals(listOf(video.id, "first"), timeline.videos.map { it.id })
            assertEquals(0, timeline.failed)
        }
    }

    @Test fun failedOriginalDoesNotDiscardDirectOrOtherTranslatedResults() = runTest {
        val listing = search.copy(filters = Filters().set("duration_from", "60"))
        val missing = video.copy(id = "2", title = "Missing")
        val direct = video.copy(id = "3", title = "Direct")
        for (failure in listOf(HttpFailure(404), javax.net.ssl.SSLException("offline"),
            com.hanestl.flule34.network.VerificationRequired("https://example.org/"))) {
            val timeline = Timeline()
            timeline.loadPage(1) { page ->
                listing.loadFeedResult(page, { listOf(missing, video) }) { _, text, number, _ ->
                    when (text) {
                        listing.query -> FeedPage(if (number == 1) listOf(direct) else emptyList())
                        missing.title -> throw failure
                        else -> FeedPage(listOf(video))
                    }
                }
            }
            assertEquals(listOf(video, direct), timeline.videos)
            assertEquals(0, timeline.failed)
            assertEquals(3, timeline.next)
        }
    }

    @Test fun translatedHitAloneDoesNotStartPageTwoWithoutRatingFilters() = runTest {
        val timeline = Timeline()
        val pages = mutableListOf<Int>()
        val fresh = video.copy(views = "42")
        timeline.loadPage(1) { page ->
            search.loadFeedResult(page, { listOf(video) }) { _, text, number, _ ->
                if (text == search.query) {
                    pages.add(number)
                    FeedPage(emptyList())
                } else FeedPage(listOf(fresh))
            }
        }
        assertEquals(listOf(1), pages)
        assertEquals(listOf(fresh), timeline.videos)
        assertFalse(timeline.more)
        assertEquals(0, timeline.failed)
    }

    @Test fun reverseMatchesDoNotAdvanceOrExhaustTheDirectQuery() = runTest {
        val listing = search.copy(filters = Filters().set("minRating", "90"))
        val match = video.copy(rating = 95)
        for (raw in listOf(emptySet(), setOf("other"))) {
            val first = listing.loadFeedResult(1, { listOf(match) }) { _, text, _, _ ->
                if (text == search.query) FeedPage(emptyList(), raw)
                else FeedPage(listOf(match), setOf(match.id))
            }
            assertEquals(listOf(match), first.videos)
            assertEquals(raw, first.rawIds)
        }
    }

    @Test fun translatedResultsUseOnlyMatchingIdsAndQueryEachOriginalOnce() = runBlocking {
        val a = video.copy(id = "2", title = "Same")
        val b = video.copy(id = "3", title = "Same")
        val calls = mutableListOf<String>()
        val result = search.loadFeedPage(1, { listOf(b, a, b) }) { site, text, page, params ->
            assertEquals(Site.R34, site)
            assertEquals(1, page)
            assertTrue(params.isEmpty())
            calls.add(text)
            if (text == search.query) listOf(video, a, video)
            else listOf(video.copy(id = "9"), a.copy(views = "42"), b.copy(duration = "1:23"))
        }
        assertEquals(listOf("Translated", "Same"), calls)
        assertEquals(listOf("3", "2", "1"), result.map { it.id })
        assertEquals("1:23", result.first().duration)
        assertEquals("42", result[1].views)
    }

    @Test fun translatedFallbackIsBoundedAndDoesNotBypassFilters() = runBlocking {
        val matches = (1..8).map { video.copy(id = "$it", title = "Original $it") }
        val calls = mutableListOf<String>()
        val local = search.loadFeedPage(1, { matches }) { _, text, _, _ ->
            calls.add(text)
            throw java.io.IOException("offline")
        }
        assertEquals(matches.take(6), local)
        assertEquals(7, calls.size)
        val filtered = search.copy(filters = Filters().toggle(Entity("tag", "7", "Sample")))
        val result = filtered.loadFeedPage(1, { matches }) { _, text, _, params ->
            assertEquals("all,7", params["tag_ids"])
            if (text == search.query) listOf(video) else emptyList()
        }
        assertEquals(listOf(video), result)
    }

    @Test fun filteredSearchRetriesFailedLookupsInsteadOfReportingNoMatches() {
        val listing = search.copy(filters = Filters().set("duration_from", "60"))
        for (failedQuery in listOf(search.query, video.title)) {
            val timeout = assertThrows(java.net.SocketTimeoutException::class.java) {
                runBlocking {
                    listing.loadFeedPage(1, { listOf(video) }) { _, text, _, _ ->
                        if (text == failedQuery) throw java.net.SocketTimeoutException(text)
                        emptyList()
                    }
                }
            }
            assertEquals(failedQuery, timeout.message)
        }
        runBlocking {
            val empty = listing.loadFeedPage(1, { listOf(video) }) { _, _, _, _ -> emptyList() }
            assertTrue(empty.isEmpty())
        }
    }

    @Test fun filteredSearchKeepsUsableResultsWhenAnotherLookupFails() = runBlocking {
        val listing = search.copy(filters = Filters().set("duration_from", "60"))
        for (failedQuery in listOf(search.query, video.title)) {
            val rows = listing.loadFeedPage(1, { listOf(video) }) { _, text, _, _ ->
                if (text == failedQuery) throw java.net.UnknownHostException(text)
                listOf(video)
            }
            assertEquals(listOf(video), rows)
        }
    }

    @Test fun otherPagesAndCollectionsSkipTranslationLookup() = runBlocking {
        for ((listing, index) in listOf(search to 2,
            search.copy(path = "/tags/1/") to 1, search.copy(query = "") to 1,
            search.copy(channel = Channel("sort", "latest", "Latest")) to 1)) {
            val result = listing.loadFeedPage(index, { error("Unexpected lookup") }) { site, text, page, params ->
                assertEquals(listing.site, site)
                assertEquals(listing.query, text)
                assertEquals(index, page)
                assertEquals(listing.params(), params)
                listOf(video)
            }
            assertEquals(listOf(video), result)
        }
    }

    @Test fun translatedSearchPreservesCancellationVerificationAndUnmatchedErrors() {
        for (failure in listOf(kotlinx.coroutines.CancellationException(),
            com.hanestl.flule34.network.VerificationRequired("https://example.org/"),
            HttpFailure(429), javax.net.ssl.SSLException("offline"))) {
            val thrown = assertThrows(failure.javaClass) {
                runBlocking { search.loadFeedPage(1, { listOf(video) }) { _, _, _, _ -> throw failure } }
            }
            assertEquals(failure.message, thrown.message)
            if (failure is kotlinx.coroutines.CancellationException) {
                assertThrows(failure.javaClass) {
                    runBlocking {
                        search.loadFeedPage(1, { listOf(video) }) { _, text, _, _ ->
                            if (text == search.query) listOf(video) else throw failure
                        }
                    }
                }
            }
        }
        assertThrows(java.io.IOException::class.java) {
            runBlocking { search.loadFeedPage(1, { emptyList() }) { _, _, _, _ -> throw java.io.IOException() } }
        }
    }

    @Test fun includeUsesIntersectionAndExclusionUsesDistinctSiteNames() {
        val filters = Filters().toggle(Entity("tag", "1", "a")).toggle(Entity("tag", "2", "b"))
            .toggle(Entity("category", "7", "c", true)).toggle(Entity("model", "4", "d", true))
        assertEquals("all,1,2", filters.params()["tag_ids"])
        assertEquals("cat:7,model:4", filters.params()["temp_skip_items"])
        assertEquals(4, filters.count)
    }

    @Test fun togglingAcrossPolarityAndPerKindLimit() {
        val five = (1..5).fold(Filters()) { f, n -> f.toggle(Entity("tag", "$n", "t$n")) }
        assertEquals(five, five.toggle(Entity("tag", "6", "extra")))
        val switched = five.toggle(Entity("tag", "2", "t2", true))
        assertEquals("all,1,3,4,5", switched.params()["tag_ids"])
        assertEquals("tag:2", switched.params()["temp_skip_items"])
        assertEquals(6, switched.toggle(Entity("model", "2", "model")).count)
        assertFalse(switched.toggle(Entity("tag", "2", "t2", true)).params().containsKey("temp_skip_items"))
    }

    @Test fun eachHomeChannelRestoresItsOwnFiltersAndTimelineAfterSearch() {
        val state = FeedState()
        val latest = Channel("path", "/latest-updates/", "Latest")
        val popular = Channel("path", "/most-popular/", "Popular")
        fun page(channel: Channel) = state.timeline(Listing(Site.R34, channel, "", state.filters, ""))
        state.syncHomeOrientation(ContentOrientation.MUSIC)
        val duration = state.filters.set("duration_from", "300")
        state.filters = duration
        val original = page(latest).apply { next = 5 }
        state.selectChannel(Site.R34, 2)
        assertEquals(Filters().set("flag1", ContentOrientation.MUSIC.flag), state.filters)
        val date = state.filters.set("post_date_to", "2026-01-01")
        state.filters = date
        assertNotSame(original.grid, page(popular).grid)
        state.search = true
        state.applySearchFilters(Filters().set("duration_to", "60"))
        state.back()
        assertEquals(date, state.filters)
        state.selectChannel(Site.R34, 1)
        assertEquals(duration, state.filters)
        assertSame(original, page(latest))
        assertEquals(5, page(latest).next)
        state.syncHomeOrientation(ContentOrientation.ALL)
        state.selectChannel(Site.R34, 2)
        assertEquals(date.set("flag1", ""), state.filters)
    }

    @Test fun changingHomeOrientationPreservesChannelRangesAndNestedSearch() {
        val state = FeedState()
        state.syncHomeOrientation(ContentOrientation.MUSIC)
        assertEquals("4747", state.filters.fields["flag1"])
        state.selectChannel(Site.R34, 3)
        val ranges = Filters().set("duration_from", "300").set("post_date_to", "2025-04-30")
            .toggle(Entity("tag", "7", "Sample"))
        state.filters = ranges.set("flag1", ContentOrientation.MUSIC.flag)
        state.search = true
        state.commitSearch("Original")
        state.applySearchFilters(Filters().set("flag1", "2109"))
        state.input = "Draft"
        val results = state.searchTimeline
        state.syncHomeOrientation(ContentOrientation.IWARA)
        assertEquals(ranges.set("flag1", "1821"), state.filters)
        assertEquals(3, state.index)
        assertEquals("Original", state.query)
        assertEquals("Draft", state.input)
        assertEquals("2109", state.searchFilters.fields["flag1"])
        assertSame(results, state.searchTimeline)
        state.syncHomeOrientation(ContentOrientation.ALL)
        assertEquals(ranges, state.filters)
    }

    @Test fun unchangedDefaultLeavesManualHomeOrientationAlone() {
        val state = FeedState()
        state.syncHomeOrientation(ContentOrientation.ALL)
        state.filters = Filters().set("flag1", "4747")
        state.syncHomeOrientation(ContentOrientation.ALL)
        assertEquals("4747", state.filters.fields["flag1"])
        state.syncHomeOrientation(ContentOrientation.STRAIGHT)
        assertEquals("2109", state.filters.fields["flag1"])
        state.filters = Filters()
        state.syncHomeOrientation(ContentOrientation.from("2109"))
        assertTrue(state.filters.fields.isEmpty())
    }

    @Test fun eachBoundedRangeCountsOnceWithoutCombiningMultiselectValues() {
        val date = Filters().set("post_date_from", "2024-01-01").set("post_date_to", "2024-01-31")
        val both = date.set("duration_from", "300").set("duration_to", "1200")
        assertEquals(2, both.count)
        assertEquals(2, both.set("duration_from", "").set("post_date_to", "").count)
        assertEquals(4, both.toggle("tags[]", "A").toggle("tags[]", "B").count)
    }

    @Test fun datesAndDurationsAllowEitherBoundAndRejectInvertedRanges() {
        val lower = Filters().set("duration_from", "1200").set("post_date_from", "2025-01-31")
        assertTrue(lower.valid)
        assertTrue(lower.set("duration_to", "1200").valid)
        assertFalse(lower.set("duration_to", "300").valid)
        assertFalse(lower.set("post_date_to", "2024-12-31").valid)
        assertTrue(lower.set("post_date_from", "").set("post_date_to", "2024-12-31").valid)
        val now = GregorianCalendar(2024, Calendar.MARCH, 1)
        assertEquals("2024-02-29", daysAgo(1, now))
        assertEquals(1, now[Calendar.DAY_OF_MONTH])
    }

    @Test fun hanimeCatalogMatchesSourceAndUsesStableKeys() {
        with(HanimeOptions) {
            assertEquals(listOf(10, 9, 9, 7, 65), listOf(genre, sort, duration, date, brands).map { it.size })
            assertEquals(listOf(9, 9, 47, 47, 24, 45, 54), tagGroups.map { it.size })
            assertEquals(235, tags.distinctBy { it.value }.size)
            assertTrue((tags + brands).none { it.value.contains("|") })
            assertEquals("最新上傳", sort[1].value)
            assertEquals("最新上传", sort[1].label("zh"))
            assertTrue(sort[1].matches("upload"))
        }
    }

    @Test fun hanimeGroupedSelectionsUseWireFormatAndCanBeCleared() {
        val filters = Filters().set("date", "2026 年 8 月").toggle("tags[]", "one").toggle("tags[]", "two")
            .toggle("brands[]", "Studio").set("broad", "on")
        assertEquals(5, filters.count)
        assertEquals("one|two", filters.params()["tags[]"])
        assertEquals("2026 年 8 月", filters.params()["date"])
        assertFalse(filters.toggle("brands[]", "Studio").params().containsKey("brands[]"))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun firstHomeAndRuleChannelSelectionsDoNotWait() = runTest {
        val state = FeedState()
        state.settleChannel()
        assertFalse(state.channelPending)
        state.selectChannel(Site.HANIME, state.index)
        assertFalse(state.channelPending)
        state.selectChannel(Site.R34, 2)
        state.settleChannel()
        assertEquals(2, state.index)
        assertFalse(state.channelPending)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test fun returningToSameChannelCannotReuseTheFirstSelectionTimer() = runTest {
        val state = FeedState()
        state.selectChannel(Site.HANIME, 2)
        val first = launch { state.settleChannel() }
        kotlinx.coroutines.delay(180)
        state.selectChannel(Site.HANIME, 3)
        state.selectChannel(Site.HANIME, 2)
        val latest = launch { state.settleChannel() }
        first.join()
        assertTrue(state.channelPending)
        latest.join()
        assertFalse(state.channelPending)
        assertEquals(2, state.index)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun onlyTheLastHanimeChannelSettlesEvenWithCachedPages() = runTest {
        val state = FeedState()
        val channels = hanimeChannels("en", "Following")
        val listing = Listing(Site.HANIME, channels[3], "", Filters(), "")
        val cached = state.timeline(listing).apply { next = 3 }
        state.selectChannel(Site.HANIME, 2)
        val previous = launch { state.settleChannel() }
        kotlinx.coroutines.delay(180)
        assertTrue(state.channelPending)
        state.selectChannel(Site.HANIME, 3)
        val selection = state.pendingSelection
        val latest = launch { state.settleChannel() }
        assertEquals(3, state.index)
        assertSame(cached, state.timeline(listing))
        previous.join()
        assertTrue(state.channelPending)
        state.selectChannel(Site.HANIME, 3)
        assertSame(selection, state.pendingSelection)
        kotlinx.coroutines.delay(179)
        assertTrue(state.channelPending)
        latest.join()
        assertEquals(480L, testScheduler.currentTime)
        assertFalse(state.channelPending)
        assertEquals(3, cached.next)
    }

    @Test fun switchingLanguageKeepsChannelGridAndPagesButNotOtherFilters() {
        val state = FeedState()
        val channel = Channel("sort", "newest", "Latest")
        val listing = Listing(Site.HANIME, channel, "", Filters(), "")
        val translated = listing.copy(channel = channel.copy(title = "最新"))
        val page = state.timeline(listing).apply { next = 4 }
        assertSame(page, state.timeline(translated))
        assertSame(page.grid, state.timeline(translated).grid)
        assertFalse(state.canPrefetch(translated))
        assertNotSame(page, state.timeline(listing.copy(filters = Filters().set("genre", "Sample"))))
        assertNotSame(page, state.timeline(listing.copy(channel = channel.copy(value = "popular"))))
        assertNotSame(page, state.timeline(listing.copy(site = Site.R34)))
    }

    @Test fun filteredEmptyBatchCanContinueToAMatchAndStopAtAnEmptySourcePage() = runTest {
        val timeline = Timeline()
        val calls = mutableListOf<Int>()
        suspend fun fetch(number: Int): FeedPage {
            calls.add(number)
            return when (number) {
                in 1..3 -> FeedPage(emptyList(), setOf("hidden-$number"))
                4 -> FeedPage(listOf(video), setOf(video.id))
                else -> FeedPage(emptyList(), emptySet())
            }
        }
        timeline.loadPage(1, ::fetch)
        assertEquals(listOf(1, 2, 3), calls)
        assertTrue(timeline.videos.isEmpty() && timeline.more)
        assertEquals(4, timeline.next)
        timeline.request(false)
        timeline.loadPage(timeline.next, ::fetch)
        assertEquals(listOf(1, 2, 3, 4, 5), calls)
        assertEquals(listOf(video), timeline.videos)
        assertFalse(timeline.more)
    }

    @Test fun filteredIdlePageCountsTowardBudgetAndRepeatedRawRowsStopUntilRefresh() = runTest {
        val timeline = Timeline()
        val first = FeedPage(emptyList(), setOf("a"))
        timeline.acceptIdlePage(first)
        assertTrue(timeline.more && timeline.needsPrefetchFill)
        assertEquals(2, timeline.next)
        val calls = mutableListOf<Int>()
        timeline.loadPage(timeline.next) { number ->
            calls.add(number)
            FeedPage(emptyList(), setOf("a", "$number"))
        }
        assertEquals(listOf(2, 3), calls)
        assertTrue(timeline.more)
        timeline.loadPage(timeline.next) { calls.add(it); first }
        assertEquals(listOf(2, 3, 4), calls)
        assertFalse(timeline.more)
        timeline.loadPage(1) { calls.add(it); first }
        assertEquals(listOf(2, 3, 4, 1, 2), calls)
        assertFalse(timeline.more)
        val empty = Timeline()
        empty.acceptIdlePage(FeedPage(emptyList(), emptySet()))
        assertFalse(empty.more || empty.needsPrefetchFill)
    }

    @Test fun shortHomePagesStopAfterThreeRequestsOrEightUniqueVideos() = runTest {
        val page = Timeline()
        val calls = mutableListOf<Int>()
        page.load(1) { number ->
            calls.add(number)
            listOf(video.copy(id = "$number"))
        }
        assertEquals(listOf(1, 2, 3), calls)
        assertTrue(page.more)
        assertEquals(4, page.next)
        page.load(page.next) { number ->
            calls.add(number)
            (3..8).map { video.copy(id = "$it") }
        }
        assertEquals(listOf(1, 2, 3, 4), calls)
        assertEquals(8, page.videos.size)
    }

    @Test fun homeFillCountsPrefetchAndStopsOnRepeatedRows() = runTest {
        val page = Timeline()
        page.acceptPrefetch(listOf(video))
        assertTrue(page.needsPrefetchFill)
        val calls = mutableListOf<Int>()
        page.load(page.next) { calls.add(it); listOf(video.copy(id = "$it")) }
        assertEquals(listOf(2, 3), calls)
        assertFalse(page.needsPrefetchFill)
        page.load(page.next) { calls.add(it); listOf(video) }
        assertEquals(listOf(2, 3, 4), calls)
        assertFalse(page.more)
        assertEquals(3, page.videos.size)
    }

    @Test fun failedHomeFillRetainsFirstPageAndRetriesTheMissingPage() = runTest {
        val page = Timeline()
        page.load(1) { if (it == 1) listOf(video) else throw java.io.IOException("Offline") }
        assertEquals(2, page.failed)
        assertEquals(2, page.next)
        assertEquals(listOf(video), page.videos)
        page.request(false)
        assertFalse(page.refresh)
        page.load(page.next) { assertEquals(2, it); emptyList() }
        assertFalse(page.more)
        assertEquals(0, page.failed)
        assertEquals(listOf(video), page.videos)
    }

    @Test fun homePullsDuringAppendRunOneRefreshWithoutRestartingTheEffect() = runTest {
        val page = Timeline().apply { videos = listOf(video); next = 2 }
        val calls = mutableListOf<Int>()
        val job = launch {
            page.load(2) { number ->
                calls.add(number)
                kotlinx.coroutines.delay(10)
                if (number == 1) (1..8).map { video.copy(id = "fresh-$it") }
                else listOf(video.copy(id = "page-$number"))
            }
        }
        testScheduler.runCurrent()
        repeat(3) { page.request(true) }
        page.request(false)
        assertTrue(page.busy && page.refresh)
        assertEquals(0, page.retry)
        assertEquals(listOf(2), calls)
        kotlinx.coroutines.delay(11)
        assertEquals(listOf(2, 1), calls)
        assertTrue(page.busy && page.refresh)
        assertEquals(2, page.videos.size)
        job.join()
        assertEquals(listOf(2, 1), calls)
        assertEquals((1..8).map { "fresh-$it" }, page.videos.map { it.id })
        assertEquals(2, page.next)
        assertFalse(page.busy || page.refresh || page.pending)
    }

    @Test fun failedQueuedHomeRefreshPreservesRowsAndRetriesPageOne() = runTest {
        val page = Timeline().apply { videos = listOf(video); next = 3 }
        val calls = mutableListOf<Int>()
        page.load(3) { number ->
            calls.add(number)
            if (number == 3) page.request(true)
            throw java.io.IOException("Offline")
        }
        assertEquals(listOf(3, 1), calls)
        assertEquals(listOf(video), page.videos)
        assertEquals(3, page.next)
        assertEquals(1, page.failed)
        assertFalse(page.busy || page.refresh)
        page.request(false)
        page.request(false)
        assertTrue(page.pending && page.refresh)
        assertEquals(1, page.retry)
        page.load(1) { emptyList() }
        assertTrue(page.videos.isEmpty())
        assertFalse(page.more || page.refresh || page.pending)
        assertEquals(0, page.failed)
    }

    @Test fun leavingChannelCancelsQueuedRefreshAndReleasesTimeline() = runTest {
        val page = Timeline()
        val calls = mutableListOf<Int>()
        val job = launch {
            page.load(1) { number ->
                calls.add(number)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        testScheduler.runCurrent()
        page.request(true)
        job.cancel()
        job.join()
        assertFalse(page.busy || page.refresh || page.pending)
        assertEquals(0, page.failed)
        page.load(1) { calls.add(it); (1..8).map { index -> video.copy(id = "$index") } }
        assertEquals(listOf(1, 1), calls)
        assertEquals(2, page.next)
    }

    @Test fun adjacentPrefetchRecoversFirstPageFailureAndRetainsSeedMetadata() {
        val seed = video.copy(site = Site.HANIME, views = "42")
        val page = Timeline().apply {
            videos = listOf(seed)
            failed = 1
            issue = com.hanestl.flule34.network.LoadIssue.VERIFY
        }
        page.acceptPrefetch(emptyList())
        assertEquals(1, page.failed)
        assertEquals(1, page.next)
        val updated = seed.copy(title = "Updated", views = "")
        page.acceptPrefetch(listOf(updated, updated))
        assertEquals(0, page.failed)
        assertEquals(com.hanestl.flule34.network.LoadIssue.GENERIC, page.issue)
        assertEquals(listOf(seed.copy(title = "Updated")), page.videos)
        assertEquals(2, page.next)
        assertTrue(page.more)
    }

    @Test fun lateAdjacentPrefetchCannotReplaceForegroundRetryOrLaterPages() {
        val state = FeedState()
        val listing = Listing(Site.HANIME, hanimeChannels("en", "Following")[2], "", Filters(), "")
        assertTrue(state.canPrefetch(listing))
        val page = state.timeline(listing)
        val incoming = listOf(video.copy(site = Site.HANIME))
        page.busy = true
        assertFalse(state.canPrefetch(listing))
        page.acceptPrefetch(incoming)
        assertTrue(page.videos.isEmpty())
        page.busy = false
        page.request(true)
        assertFalse(state.canPrefetch(listing))
        page.acceptPrefetch(incoming)
        assertEquals(1, page.next)
        assertTrue(page.pending && page.refresh)
        page.pending = false
        page.refresh = false
        page.next = 4
        page.failed = 4
        page.videos = listOf(incoming.single().copy(id = "foreground"))
        page.acceptPrefetch(incoming)
        assertEquals("foreground", page.videos.single().id)
        assertEquals(4, page.next)
        assertEquals(4, page.failed)
    }

    @Test fun adjacentHomeChannelsWrapWithoutPrefetchingSubscriptionsOrDuplicates() {
        val channels = hanimeChannels("en", "Following")
        assertEquals(listOf(channels.last(), channels[1]), adjacentChannels(channels, 0))
        assertEquals(listOf(channels[2]), adjacentChannels(channels, 1))
        assertEquals(listOf(channels[11]), adjacentChannels(channels, 12))
        assertEquals(listOf(channels[1]), adjacentChannels(channels.take(2), 0))
        assertTrue(adjacentChannels(emptyList(), 0).isEmpty())
        assertTrue(adjacentChannels(channels, -1).isEmpty())
    }

    @Test fun channelLabelsAreLocalizedButRequestsAreStable() {
        val en = hanimeChannels("en", "Following")
        val ja = hanimeChannels("ja", "フォロー")
        assertEquals(13, en.size)
        assertTrue(en[0].following)
        assertEquals("最新上市", en[1].value)
        assertEquals(en.map { it.params(Filters()) }, ja.map { it.params(Filters()) })
        assertEquals("2.5D", normalizeSection(" 2.5D動畫 更多 arrow_forward_ios"))
    }

    @Test fun resetReplacesSeedRowsButKeepsMissingMetadata() {
        val seed = listOf(video.copy(views = "42", preview = "url"), video.copy(id = "2"))
        val updated = mergePage(seed, listOf(video.copy(title = "Latest"), video), true)
        assertEquals(listOf(video.copy(title = "Latest", views = "42", preview = "url")), updated)
        assertTrue(mergePage(seed, emptyList(), true).isEmpty())
        assertEquals(seed, mergePage(seed, listOf(video), false))
        assertEquals(3, mergePage(seed, listOf(video.copy(id = "3")), false).size)
    }

    @Test fun historyRequiresOwnerOptInAndNonBlankQuery() {
        assertFalse(shouldSaveHistory(null, true, "term"))
        assertFalse(shouldSaveHistory("", true, "term"))
        assertFalse(shouldSaveHistory("user", false, "term"))
        assertFalse(shouldSaveHistory("user", true, " "))
        assertTrue(shouldSaveHistory("user", true, "term"))
    }

    @Test fun previewTriesTitleThenDistinctSlugWithoutQuery() {
        assertEquals(listOf("Title", "sample video"), previewQueries(video))
        assertEquals(listOf("Title"), previewQueries(video.copy(url = "https://example.org/video/1/")))
    }
}
