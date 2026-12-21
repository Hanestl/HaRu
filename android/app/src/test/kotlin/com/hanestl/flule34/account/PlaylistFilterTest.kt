package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.FeedPage
import org.junit.Assert.*
import org.junit.Test

class PlaylistFilterTest {
    @Test fun ruleDirectoryCountsKeepZeroAndIgnoreNumericTitles() {
        val html = listOf("1,230 videos", "0 videos", "<span class=added>1.5K</span>", "").mapIndexed { i, text ->
            "<div class=item><a href=/playlists/$i/sample/><span class=title>Season 42</span></a>$text</div>"
        }.joinToString("")
        val rows = AccountParser.playlists(Site.R34, org.jsoup.Jsoup.parse(html, Site.R34.base))
        assertEquals(listOf(1230, 0, 1500, null), rows.map { it.videoCount })
    }

    @Test fun ruleDirectorySortKeepsTiesAndUnknownCountsLast() {
        val rows = listOf("Zulu", "Beta", "beta", "Alpha").mapIndexed { i, name ->
            CollectionItem("$i", name, "", videoCount = listOf(null, 8, 8, 0)[i])
        }
        fun ids(sort: RuleListSort, query: String = "") = visibleRulePlaylists(rows, query, sort).map { it.id }
        assertEquals(listOf("0", "1", "2", "3"), ids(RuleListSort.SOURCE))
        assertEquals(listOf("3", "1", "2", "0"), ids(RuleListSort.NAME))
        assertEquals(listOf("1", "2"), ids(RuleListSort.NAME, "  bET "))
        assertEquals(listOf("1", "2", "3", "0"), ids(RuleListSort.COUNT))
    }

    @Test fun ruleDirectorySkipsDuplicatePagesAndRetainsLastCompleteResultOnStall() = kotlinx.coroutines.test.runTest {
        var stall = false
        val calls = mutableListOf<Int>()
        val pages = ShelfPages(playlistSite = Site.R34) { n ->
            calls.add(n)
            val id = if (stall || n < 3) "a" else "b"
            if (!stall && n == 4) Page() else Page(items = listOf(CollectionItem(id, "$id$n", "")))
        }
        pages.load(1)
        assertEquals(listOf("a2", "b3"), pages.content.items.map { it.name })
        val old = pages.content
        calls.clear()
        stall = true
        try { pages.load(1); fail("Expected stalled pagination") } catch (_: java.io.IOException) { }
        assertEquals(listOf(1, 2, 3, 4), calls)
        assertSame(old, pages.content)
    }

    @Test fun subscriptionReturnKeepsFreshPartialScanButDropsExpiredEntries() {
        val pages = ShelfPages { Page() }
        val fresh = SubscriptionStamp(999, 810)
        val cached = SubscriptionStamp(950, 800)
        pages.subscriptionStamps.putAll(mapOf("newer" to fresh, "partial" to fresh,
            "expired" to SubscriptionStamp(700, 400)))
        pages.restoreStamps(mapOf("newer" to cached, "other" to cached), 1000, sameGeneration = true)
        assertEquals(mapOf("newer" to fresh, "partial" to fresh, "other" to cached), pages.subscriptionStamps)
    }

    @Test fun subscriptionReturnDiscardsPreviousGenerationAndRemovedItems() {
        val pages = ShelfPages { Page() }
        val cached = SubscriptionStamp(950, 800)
        pages.subscriptionStamps["old"] = SubscriptionStamp(999, 810)
        pages.restoreStamps(mapOf("new" to cached), 1000, sameGeneration = false)
        assertEquals(mapOf("new" to cached), pages.subscriptionStamps)
        pages.subscriptionRemoved(CollectionItem("new", "Sample", "/members/new/"))
        assertTrue(pages.subscriptionStamps.isEmpty())
    }

    private fun video(id: String, title: String, duration: String, views: String) =
        Video(Site.R34, id, title, "", duration = duration, views = views)
    private val rows = listOf(video("1", "Test B", "20:00", "1,201"), video("2", "Test A", "5:00", "1.2K"),
        video("3", "Other", "1:00:00", "2万"), video("4", "Test A", "", ""))

    private val nova = CollectionItem("name:Nova", " Nova ", "")

    @Test fun hanimeArtistPageKeepsSiteDefaultOrderAndOnlyExactAuthors() = kotlinx.coroutines.test.runTest {
        val videos = listOf("Nova Team", "  nOvA ", "", "NOVA", "Other").mapIndexed { i, author ->
            Video(Site.HANIME, "$i", "Nova", "", author = author)
        }
        val page = hanimeArtistPage(nova, 3) { site, query, number, filters ->
            assertEquals(Site.HANIME, site)
            val url = com.hanestl.flule34.network.feedUrl(site, query, number, filters)
            assertEquals("/search", url.encodedPath)
            assertEquals("Nova", url.queryParameter("query"))
            assertEquals("3", url.queryParameter("page"))
            assertNull(url.queryParameter("sort"))
            FeedPage(videos)
        }
        assertEquals(listOf(videos[1], videos[3]), page.videos)
    }

    @Test fun hanimeArtistPageDoesNotFallBackWhenOnlyOtherAuthorsMatchSearch() = kotlinx.coroutines.test.runTest {
        val result = hanimeArtistPage(nova, 1) { _, _, _, _ ->
            FeedPage(listOf(Video(Site.HANIME, "1", "Nova", "", author = "Nova Two"),
                Video(Site.HANIME, "2", "Nova", "", author = " ")))
        }
        assertTrue(result.empty)
    }

    @Test fun filteredArtistPagesKeepTheirCursorAndRespectTheThreePageLimit() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val cache = ShelfCache()
        val key = ShelfKey(Site.HANIME, "user", Shelf.FOLLOWING, id = "artist")
        fun visit() = ShelfPages(cacheKey = key, cache = cache) { n ->
            hanimeArtistPage(nova, n) { _, _, number, _ ->
                calls += number
                FeedPage(if (number > 4) emptyList() else listOf(Video(Site.HANIME, "$number", "Test", "",
                    author = if (number == 4) "Nova" else "Other")))
            }
        }
        visit().pageRead(1, PlaylistFilter()).invoke()
        val pages = visit()
        assertEquals(listOf(1, 2, 3), calls)
        assertTrue(pages.content.empty)
        assertFalse(pages.end)
        pages.pageRead(pages.number + 1, PlaylistFilter()).invoke()
        assertEquals(listOf(1, 2, 3, 4, 5), calls)
        assertEquals(listOf("4"), pages.content.videos.map { it.id })
        assertTrue(pages.end)
    }

    @Test fun hanimeArtistPageFallsBackIndependentlyOnUnlabelledPages() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { n ->
            hanimeArtistPage(nova, n) { _, _, number, _ ->
                calls.add(number)
                FeedPage(when (number) {
                    1 -> listOf(Video(Site.HANIME, "1", "First", "", author = "Nova"))
                    2 -> listOf(Video(Site.HANIME, "2", "Second", "", author = "  "),
                        Video(Site.HANIME, "3", "Third", ""))
                    else -> emptyList()
                })
            }
        }
        pages.pageRead(1, PlaylistFilter()).invoke()
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf("1", "2", "3"), pages.content.videos.map { it.id })
        assertTrue(pages.end)
    }

    @Test fun hanimeArtistSearchTrimsAndIgnoresCaseButNameOrderUsesOriginalSpelling() {
        val items = listOf("blue", "Blue", "Stone", "BLUE").map { CollectionItem(it, it, "") }
        assertEquals(items, visibleHanimeArtists(items, " ", false))
        assertEquals(listOf("blue", "Blue", "BLUE"), visibleHanimeArtists(items, "  Blu ", false).map { it.name })
        assertEquals(listOf("BLUE", "Blue", "blue"), visibleHanimeArtists(items, "blu", true).map { it.name })
        assertTrue(visibleHanimeArtists(items, "missing", true).isEmpty())
    }

    @Test fun hanimeDirectoryStopsOnDuplicatePageAndKeepsFirstOccurrence() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val pages = ShelfPages(playlistSite = Site.HANIME) { n ->
            calls.add(n)
            val ids = if (n == 1) listOf("a", "b") else listOf("b", "c")
            Page(items = ids.map { CollectionItem(it, "$it-$n", "/sample/") })
        }
        pages.load(1)
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(listOf("a-1", "b-1", "c-2"), pages.content.items.map { it.name })
        assertTrue(pages.end)
    }

    @Test fun hanimeDirectoryCapsDistinctPagesAndStopsAtFirstEmptyPage() = kotlinx.coroutines.test.runTest {
        var limit = 99
        val pages = ShelfPages(playlistSite = Site.HANIME) { n ->
            if (n > limit) Page() else Page(items = listOf(CollectionItem("$n", "List $n", "/sample/")))
        }
        pages.load(1)
        assertEquals(50, pages.number)
        assertEquals(50, pages.content.items.size)
        limit = 0
        pages.load(1)
        assertEquals(1, pages.number)
        assertTrue(pages.content.empty && pages.end)
    }

    @Test fun hanimeDirectoryRefreshPublishesOnlyCompleteResults() = kotlinx.coroutines.test.runTest {
        var generation = 1
        val pages = ShelfPages(playlistSite = Site.HANIME) { n ->
            if (n == 2 && generation == 2) throw java.io.IOException("Offline")
            if (n > 2) Page() else Page(items = listOf(CollectionItem("$generation-$n", "List", "/sample/")))
        }
        pages.load(1)
        val previous = pages.content
        val tasks = Tasks(this)
        generation = 2
        tasks.launchRefresh(pages.pageRead(1, null))
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.error != 0)
        assertSame(previous, pages.content)
        generation = 3
        tasks.retryOr { error("Missing directory retry") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf("3-1", "3-2"), pages.content.items.map { it.id })
    }

    @Test fun hanimeDirectoryParsesOnlyPositiveCountsFromCardStats() {
        val html = listOf("1,234 videos", "0", "unknown").mapIndexed { index, stat ->
            "<div class=user-tab-item-wrapper><a href='/playlist?list=list$index'>Open</a>" +
                "<div class=title>List $index</div><div class=stat-item>$stat</div></div>"
        }.joinToString("")
        val cards = AccountParser.playlists(Site.HANIME, org.jsoup.Jsoup.parse(html, Site.HANIME.base))
        assertEquals(listOf(1234, null, null), cards.map { it.videoCount })
    }

    @Test fun emptyVideoMessagesFollowTheSiteAndShelf() {
        assertEquals(R.string.libscope_empty_rule_history, emptyVideoLabel(Site.R34, Shelf.HISTORY))
        assertEquals(R.string.libscope_empty_han_history, emptyVideoLabel(Site.HANIME, Shelf.HISTORY))
        assertEquals(R.string.libscope_empty_favorites, emptyVideoLabel(Site.R34, Shelf.FAVORITES))
        assertEquals(R.string.libscope_empty_likes, emptyVideoLabel(Site.HANIME, Shelf.LIKES))
        assertEquals(R.string.libscope_empty_saved, emptyVideoLabel(Site.HANIME, Shelf.SAVED))
        assertEquals(R.string.libscope_empty_rule_playlist, emptyVideoLabel(Site.R34, Shelf.PLAYLISTS))
        assertEquals(R.string.libscope_empty_han_playlist, emptyVideoLabel(Site.HANIME, Shelf.PLAYLISTS))
        Site.entries.forEach { assertEquals(R.string.libscope_empty_subscription, emptyVideoLabel(it, Shelf.FOLLOWING)) }
    }

    @Test fun historySortKeepsQueryAndRatingWithoutReorderingServerMatches() {
        val original = PlaylistFilter(query = "Test", minRating = 80, length = PlaylistLength.SHORT)
        val videos = listOf(video("1", "Test Z", "2:00", "1"), video("2", "Test A", "2:30", "999"),
            video("3", "Other", "1:00", "8"), video("4", "Test long", "25:00", "3")).map { it.copy(rating = 90) } +
            video("5", "Test low", "1:00", "8").copy(rating = 50)
        for ((order, wire) in listOf(PlaylistOrder.VIEWS to "popular", PlaylistOrder.OLDEST to "oldest")) {
            val selected = original.copy(order = order)
            assertEquals(wire, selected.historySort)
            assertEquals(original, selected.historyLocalFilter())
            assertEquals(listOf("1", "2"), selected.historyLocalFilter().select(videos).map { it.id })
            assertEquals(3, selected.activeCount)
        }
        val title = original.copy(order = PlaylistOrder.TITLE)
        assertEquals("latest", title.historySort)
        assertEquals(listOf("2", "1"), title.historyLocalFilter().select(videos).map { it.id })
        assertEquals("latest", original.historySort)
    }

    @Test fun historyPageIdentityFollowsServerSortTransitionsEvenWithTheSameRequest() {
        val source = PlaylistFilter(query = "Sample", minRating = 80)
        val title = source.copy(order = PlaylistOrder.TITLE)
        assertEquals(source.historySort, title.historySort)
        assertNotEquals(source.historyPageOrder, title.historyPageOrder)
        val serverOrders = listOf(PlaylistOrder.SOURCE, PlaylistOrder.VIEWS, PlaylistOrder.OLDEST)
        val orders = serverOrders + listOf(PlaylistOrder.TITLE, PlaylistOrder.RATING, PlaylistOrder.LONGEST)
        for (before in orders) for (after in orders) {
            val previous = source.copy(order = before)
            val next = source.copy(order = after, query = "Other", minRating = 90)
            val reload = before != after && (before in serverOrders || after in serverOrders)
            assertEquals("$before -> $after", reload, previous.historyPageOrder != next.historyPageOrder)
        }
    }

    @Test fun historyServerOrderAloneDoesNotTriggerFivePageFilterScan() {
        val popular = PlaylistFilter(order = PlaylistOrder.VIEWS)
        assertFalse(popular.historyLocalFilter().shouldLoadMore(0, false))
        assertTrue(popular.copy(query = "Sample").historyLocalFilter().shouldLoadMore(0, false))
        assertEquals(1, popular.activeCount)
    }

    @Test fun badgeCountsFilterGroupsButNotSearch() {
        val search = PlaylistFilter(query = "test")
        assertEquals(0, search.activeCount)
        assertTrue(search.active)
        val custom = search.copy(custom = DurationBounds(10, 90))
        assertEquals(1, custom.activeCount)
        assertEquals(1, custom.copy(length = PlaylistLength.SHORT).activeCount)
        assertEquals(4, custom.copy(order = PlaylistOrder.TITLE, minRating = 80, minVotes = 5).activeCount)
    }

    @Test fun resettingFiltersAndClearingSearchAreIndependent() {
        val selected = PlaylistFilter(query = "test", order = PlaylistOrder.TITLE, length = PlaylistLength.SHORT)
        assertEquals(listOf("2"), selected.select(rows).map { it.id })
        assertEquals(2, selected.copy(query = "").activeCount)
        val reset = selected.resetFilters()
        assertEquals(0, reset.activeCount)
        assertEquals("test", reset.query)
        assertEquals(listOf("1", "2", "4"), reset.select(rows).map { it.id })
    }

    @Test fun filteredQueueOnlyIncludesMatchesInStableOrder() {
        val filter = PlaylistFilter(" test ", PlaylistOrder.TITLE)
        assertEquals(listOf("2", "4", "1"), filter.select(rows).map { it.id })
        assertTrue(filter.queueComplete(false))
        assertTrue(PlaylistFilter("missing").select(rows).isEmpty())
        assertSame(rows, PlaylistFilter().select(rows))
        assertFalse(PlaylistFilter().queueComplete(false))
    }

    @Test fun unknownDurationsAreExcludedOnlyForExplicitRanges() {
        assertEquals(rows.take(2), PlaylistFilter(length = PlaylistLength.MEDIUM).select(rows))
        assertEquals(listOf(rows[0], rows[2]), PlaylistFilter(length = PlaylistLength.LONG).select(rows))
        assertEquals(listOf(rows[1]), PlaylistFilter(length = PlaylistLength.SHORT).select(rows))
        assertEquals(listOf(rows[2]), PlaylistFilter(length = PlaylistLength.EXTRA_LONG).select(rows))
        assertTrue(PlaylistLength.EXTRA_LONG.includes(36000L))
        assertFalse(PlaylistLength.EXTRA_LONG.includes(36001L))
        assertEquals(listOf("3", "1", "2", "4"), PlaylistFilter(order = PlaylistOrder.LONGEST).select(rows).map { it.id })
        assertEquals(listOf("3", "1", "2", "4"), PlaylistFilter(order = PlaylistOrder.VIEWS).select(rows).map { it.id })
    }

    @Test fun viewCountsKeepExactIntegersAndRejectInvalidOrOverflowingLabels() {
        val cases = mapOf(
            "0" to 0L, "1,234" to 1234L, " 1.001 k " to 1001L, "1.2M" to 1200000L,
            "4.5b" to 4500000000L, "3.2万" to 32000L, "3.2萬" to 32000L,
            "2.01亿" to 201000000L, "2.01億" to 201000000L, Long.MAX_VALUE.toString() to Long.MAX_VALUE,
        )
        for ((raw, expected) in cases) assertEquals(raw, expected, rows.first().copy(views = raw).viewCount())
        for (raw in listOf("", "--", "-1", "bad42", "1.2.3M", "0.0001K", "9223372036854775808", "99999999999B")) {
            assertNull(raw, rows.first().copy(views = raw).viewCount())
        }
    }

    @Test fun sortKeysKeepStableTiesAndUnknownValuesAfterZero() {
        val source = listOf(
            video("a", "beta", "", "?"), video("b", "Alpha", "01:00", "1.2K"),
            video("c", "alpha", "0:01:00", "1,200"), video("d", "Gamma", "00:00", "0"),
            video("e", "Delta", "1:60", ""), video("f", "Beta", "1:01", "1.21k"),
        )
        fun ids(order: PlaylistOrder, bounds: DurationBounds = DurationBounds(null, null)) =
            PlaylistFilter(order = order, custom = bounds).select(source).joinToString("") { it.id }
        assertEquals("bcafed", ids(PlaylistOrder.TITLE))
        assertEquals("fbcdae", ids(PlaylistOrder.VIEWS))
        assertEquals("fbcdae", ids(PlaylistOrder.LONGEST))
        assertEquals("fbc", ids(PlaylistOrder.LONGEST, DurationBounds(60, 61)))
    }

    @Test fun paginationThresholdUsesTheSamePredicatesWithoutSorting() {
        val filter = PlaylistFilter(query = " Test ", order = PlaylistOrder.LONGEST, minVotes = 2,
            custom = DurationBounds(300, 1200))
        val source = List(5) { rows }.flatten().map { it.copy(ratingVotes = 2) }
        assertFalse(filter.hasEnoughMatches(source.take(13)))
        assertTrue(filter.hasEnoughMatches(source.take(14)))
        assertFalse(filter.copy(minVotes = 3).hasEnoughMatches(source))
    }

    @Test fun customBoundsSupportOneSidedAndExactSecondRanges() {
        fun filter(min: String, max: String) = PlaylistFilter(custom = requireNotNull(DurationBounds.parse(min, max)))
        assertEquals(rows.take(1), filter("1200", "1200").select(rows))
        assertEquals(listOf(rows[2]), filter("1201", "").select(rows))
        assertEquals(listOf(rows[1]), filter("", "1199").select(rows))
        assertTrue(filter("0", "36000").queueComplete(false))
        assertSame(rows, filter("", "").select(rows))
    }

    @Test fun customBoundsRejectInvalidInput() {
        for (bad in listOf("-1", "36001", "1.5", "NaN", "99999999999999999")) {
            assertNull(DurationBounds.parse(bad, ""))
            assertNull(DurationBounds.parse("", bad))
        }
        assertNull(DurationBounds.parse("301", "300"))
    }

    @Test fun scoresAndVotesAreIndependentAndInclusive() {
        val source = listOf(rows[0].copy(rating = 95, ratingVotes = 10), rows[1].copy(rating = 80, ratingVotes = 50), rows[2])
        assertEquals(source.take(1), PlaylistFilter(minRating = 95, minVotes = 10).select(source))
        assertEquals(source, PlaylistFilter(order = PlaylistOrder.RATING).select(source))
        assertEquals(listOf(source[1], source[0], source[2]), PlaylistFilter(order = PlaylistOrder.VOTES).select(source))
        assertTrue(PlaylistFilter(minVotes = 5).queueComplete(false))
    }

    @Test fun relativeAndCalendarAgesKeepUnknownLastAndTiesStable() {
        val source = rows.zip(listOf("2 days ago", "今天", "2 天前", "unknown")) { v, age -> v.copy(publishedLabel = age) }
        assertEquals(listOf("2", "1", "3", "4"), PlaylistFilter(order = PlaylistOrder.NEWEST).select(source).map { it.id })
        assertEquals(listOf("1", "3", "2", "4"), PlaylistFilter(order = PlaylistOrder.OLDEST).select(source).map { it.id })
        assertEquals(7200L, publishedAge("2 小時前", 0))
        assertNull(publishedAge("2026-02-30", 0))
        assertTrue(publishedAge("2020-01-01", 1800000000L)!! > 0)
    }

    @Test fun absoluteTimesKeepOffsetsAndSortBetweenRelativeLabels() {
        val now = java.time.Instant.parse("2026-06-01T12:00:00Z").epochSecond
        val labels = listOf("unknown", "yesterday", "2026-06-01T18:30:00+08:00", "2 hours ago", "2026-06-01T11:00:00Z")
        assertEquals(listOf(4, 2, 3, 1, 0), labels.indices.sortedBy { publishedAge(labels[it], now) ?: Long.MAX_VALUE })
        assertEquals(5400L, publishedAge(labels[2], now))
        val local = java.time.LocalDateTime.of(2026, 6, 1, 12, 0).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
        assertEquals(3600L, publishedAge("2026-06-01 11:00:00", local))
        assertNull(publishedAge("2026-06-01 invalid", now))
    }

    @Test fun videoRemovalRefillsBeforeScrollSearchOrQueueCanSkipTheShiftedRow() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        val source = (1..7).map { video("$it", "Test", "", "") }.toMutableList()
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { n ->
            calls += n
            Page(videos = source.drop((n - 1) * 2).take(2))
        }
        pages.load(1)
        pages.load(2)
        pages.videoRemoved(source.removeAt(0))
        pages.requestNext(tasks)
        pages.searchMore(tasks, PlaylistFilter())
        assertFalse(tasks.busy)
        assertTrue(pages.needsRefill)
        pages.refillVideos()
        assertEquals(listOf("2", "3", "4", "5"), pages.content.videos.map { it.id })
        assertFalse(pages.needsRefill || pages.end)
        pages.load(pages.number + 1)
        assertEquals(source, pages.content.videos)
        assertEquals(listOf(1, 2, 2, 3), calls)
    }

    @Test fun staleVideoProbeRetriesOnlyTheReadAndExcludesRemovedIds() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        val calls = mutableListOf<Int>()
        var writes = 0
        val pages = ShelfPages { n ->
            calls += n
            if (calls.size == 3) throw java.io.IOException("Offline")
            val stale = rows.first().copy(title = "Old")
            Page(videos = if (n == 1) listOf(stale) else listOf(stale, rows[1]))
        }
        pages.load(1)
        tasks.launchTask { writes++; pages.videoRemoved(rows.first()) }
        testScheduler.advanceUntilIdle()
        tasks.launchRead { pages.refillVideos() }
        testScheduler.advanceUntilIdle()
        assertTrue(pages.needsRefill && tasks.canRetryRead && pages.content.empty)
        assertEquals(1, pages.number)
        tasks.retryOr { error("Expected read retry") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 1, 2, 1, 2), calls)
        assertEquals(listOf(rows[1]), pages.content.videos)
        assertFalse(pages.needsRefill || pages.end)
        assertEquals(1, writes)
    }

    @Test fun videoRefillStopsAfterOneStaleProbeAndRefreshResetsRemovedIds() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { n -> calls += n; Page(videos = rows.take(1)) }
        pages.load(1)
        pages.videoRemoved(rows.first())
        pages.refillVideos()
        assertTrue(pages.end && pages.content.empty && !pages.needsRefill)
        pages.load(1)
        assertEquals(rows.take(1), pages.content.videos)
        pages.load(2)
        pages.videoRemoved(rows.first())
        pages.refillVideos()
        assertTrue(pages.end && pages.content.empty && !pages.needsRefill)
        assertEquals(listOf(1, 1, 2, 1, 2), calls)
    }

    @Test fun subscriptionRefillProbesPastStaleBoundaryWithoutRestoringRemovedItem() = kotlinx.coroutines.test.runTest {
        val removed = CollectionItem("1", "Removed", "/members/1/")
        val next = CollectionItem("2", "Next", "/members/2/")
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { n ->
            calls.add(n)
            when (n) {
                1 -> Page(items = listOf(removed))
                2 -> Page(items = listOf(removed.copy(id = "old"), next))
                else -> Page()
            }
        }
        pages.load(1)
        pages.subscriptionRemoved(removed)
        pages.refillSubscriptions()
        assertEquals(listOf(next), pages.content.items)
        assertEquals(2, pages.number)
        assertFalse(pages.end || pages.needsSubscriptionRefill)
        val tasks = Tasks(this)
        pages.requestNext(tasks)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 1, 2, 3), calls)
        assertTrue(pages.end)
    }

    @Test fun subscriptionRefillStopsAtEmptyBoundaryOrOneDuplicateProbe() = kotlinx.coroutines.test.runTest {
        val removed = CollectionItem("1", "Removed", "/members/1/")
        for (stale in listOf(false, true)) {
            val calls = mutableListOf<Int>()
            val pages = ShelfPages { n ->
                calls.add(n)
                if (stale || calls.size == 1) Page(items = listOf(removed)) else Page()
            }
            pages.load(1)
            pages.subscriptionRemoved(removed)
            pages.refillSubscriptions()
            assertEquals(if (stale) listOf(1, 1, 2) else listOf(1, 1), calls)
            assertTrue(pages.content.empty && pages.end && !pages.needsSubscriptionRefill)
        }
    }

    @Test fun subscriptionRefillProbeFailureDoesNotAdvanceOrSkipShiftedRowsOnRetry() = kotlinx.coroutines.test.runTest {
        val removed = CollectionItem("1", "Removed", "/members/1/")
        val shifted = CollectionItem("2", "Shifted", "/members/2/")
        val calls = mutableListOf<Int>()
        val tasks = Tasks(this)
        val pages = ShelfPages { n ->
            calls.add(n)
            if (n == 2) throw java.io.IOException("Offline")
            Page(items = listOf(if (calls.size < 4) removed else shifted))
        }
        pages.load(1)
        pages.subscriptionRemoved(removed)
        tasks.launchRead { pages.refillSubscriptions() }
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.canRetryRead && pages.needsSubscriptionRefill && pages.content.empty)
        assertEquals(1, pages.number)
        tasks.retryOr { error("Expected refill retry") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 1, 2, 1), calls)
        assertEquals(listOf(shifted), pages.content.items)
        assertEquals(1, pages.number)
        assertFalse(pages.needsSubscriptionRefill || pages.end)
    }

    @Test fun subscriptionRemovalRefillsLastLoadedPageWithoutSkippingShiftedRow() = kotlinx.coroutines.test.runTest {
        val entries = (1..7).map { CollectionItem("$it", "Source $it", "/members/$it/") }.toMutableList()
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { n ->
            calls.add(n)
            Page(items = entries.drop((n - 1) * 2).take(2))
        }
        pages.load(1)
        pages.load(2)
        pages.subscriptionRemoved(entries.removeAt(0))
        assertTrue(pages.needsSubscriptionRefill)
        pages.refillSubscriptions()
        assertFalse(pages.needsSubscriptionRefill)
        assertEquals(2, pages.number)
        assertEquals(listOf("2", "3", "4", "5"), pages.content.items.map { it.id })
        pages.load(3)
        assertEquals(entries, pages.content.items)
        assertEquals(listOf(1, 2, 2, 3), calls)
    }

    @Test fun subscriptionRemovalRetriesOnlyTheBoundaryReadAndIgnoresStaleRows() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        val removed = CollectionItem("1", "Former", "/members/1/")
        val next = CollectionItem("2", "Next", "/members/2/")
        var reads = 0
        var writes = 0
        val pages = ShelfPages { n ->
            assertEquals(1, n)
            when (++reads) {
                1 -> Page(items = listOf(removed))
                2 -> throw java.io.IOException("Offline")
                else -> Page(items = listOf(removed.copy(id = "stale"), next))
            }
        }
        pages.load(1)
        tasks.launchTask { writes++; pages.subscriptionRemoved(removed) }
        testScheduler.advanceUntilIdle()
        tasks.launchRead { pages.refillSubscriptions() }
        testScheduler.advanceUntilIdle()
        assertTrue(pages.content.empty && pages.needsSubscriptionRefill && tasks.canRetryRead)
        tasks.retryOr { error("Expected boundary read") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(next), pages.content.items)
        assertEquals(1, writes)
        assertEquals(3, reads)
        assertFalse(pages.needsSubscriptionRefill)
    }

    @Test fun subscriptionRemovalAtKnownEndAndAfterRefreshNeedsNoExtraRead() = kotlinx.coroutines.test.runTest {
        val only = CollectionItem("1", "Only", "/members/1/")
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { n -> calls.add(n); if (n == 1) Page(items = listOf(only)) else Page() }
        pages.load(1)
        pages.subscriptionRemoved(only)
        pages.load(1)
        assertFalse(pages.needsSubscriptionRefill)
        pages.load(2)
        pages.subscriptionRemoved(only)
        pages.refillSubscriptions()
        assertTrue(pages.end && pages.content.empty && !pages.needsSubscriptionRefill)
        assertEquals(listOf(1, 1, 2), calls)
    }

    @Test fun nearEndRequestsWaitForFirstPageAndDoNotOverlapOrRunPastDuplicates() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val tasks = Tasks(this)
        val pages = ShelfPages { n ->
            calls.add(n)
            kotlinx.coroutines.delay(10)
            Page(items = listOf(CollectionItem(n.coerceAtMost(2).toString(), "Offline", "/sample/")))
        }
        pages.requestNext(tasks)
        assertTrue(calls.isEmpty() && !tasks.busy)
        pages.load(1)
        repeat(3) { pages.requestNext(tasks) }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2), calls)
        assertEquals(2, pages.content.items.size)
        pages.requestNext(tasks)
        testScheduler.advanceUntilIdle()
        assertTrue(pages.end)
        pages.requestNext(tasks)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 3), calls)
    }

    @Test fun failedScrollWaitsForExplicitRetryOfTheSamePage() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val tasks = Tasks(this)
        val pages = ShelfPages { n ->
            calls.add(n)
            if (calls.size == 2) throw java.io.IOException("Offline")
            Page(items = listOf(CollectionItem(n.toString(), "Offline", "/sample/")))
        }
        pages.load(1)
        pages.requestNext(tasks)
        testScheduler.advanceUntilIdle()
        assertEquals(1, pages.number)
        assertTrue(tasks.error != 0)
        pages.requestNext(tasks)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2), calls)
        tasks.retryOr { error("Should retry page two") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 2), calls)
        assertEquals(2, pages.content.items.size)
        assertEquals(0, tasks.error)
    }

    @Test fun pullsDuringPaginationShareOneRefreshAndReplaceOldRows() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val tasks = Tasks(this)
        val pages = ShelfPages { n ->
            calls.add(n)
            kotlinx.coroutines.delay(10)
            Page(items = listOf(CollectionItem(calls.size.toString(), "Offline", "/sample/")))
        }
        pages.load(1)
        pages.requestNext(tasks)
        testScheduler.runCurrent()
        repeat(3) { tasks.launchRefresh { pages.load(1) } }
        assertTrue(tasks.busy && tasks.refreshing)
        assertEquals(listOf(1, 2), calls)
        kotlinx.coroutines.delay(11)
        assertEquals(listOf(1, 2, 1), calls)
        assertTrue(tasks.busy && tasks.refreshing)
        pages.requestNext(tasks)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 1), calls)
        assertEquals(1, pages.number)
        assertEquals("3", pages.content.items.single().id)
        assertFalse(tasks.busy || tasks.refreshing)
    }

    @Test fun queuedRefreshFailureRetriesFirstPageNotTheFailedAppend() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val tasks = Tasks(this)
        val pages = ShelfPages { n ->
            calls.add(n)
            if (calls.size in 2..3) throw java.io.IOException("Offline")
            Page(items = listOf(CollectionItem(calls.size.toString(), "Offline", "/sample/")))
        }
        pages.load(1)
        pages.requestNext(tasks)
        tasks.launchRefresh { pages.load(1) }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 1), calls)
        assertTrue(tasks.error != 0)
        assertFalse(tasks.refreshing)
        assertEquals("1", pages.content.items.single().id)
        tasks.retryOr { error("Expected the queued read") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 1, 1), calls)
        assertEquals("4", pages.content.items.single().id)
        assertEquals(0, tasks.error)
    }

    @Test fun cancelledReadsAndFailedWritesDoNotRunQueuedRefresh() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        var refreshes = 0
        tasks.launchRead { throw kotlinx.coroutines.CancellationException() }
        tasks.launchRefresh { refreshes++ }
        testScheduler.advanceUntilIdle()
        assertFalse(tasks.busy || tasks.refreshing)
        assertEquals(0, tasks.error)
        tasks.launchTask { throw java.io.IOException("Offline") }
        tasks.launchRefresh { refreshes++ }
        assertFalse(tasks.refreshing)
        testScheduler.advanceUntilIdle()
        assertEquals(0, refreshes)
        assertTrue(tasks.error != 0)
    }

    @Test fun shortFeedsCountVisibleRowsAndRefreshWithoutOldMatches() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        val calls = mutableListOf<Int>()
        var refreshed = false
        val pages = ShelfPages { page ->
            calls.add(page)
            val title = if (refreshed && page == 1) "Other" else "Sample"
            Page(videos = (1..4).map { video("$refreshed:$page:$it", title, "1:00", "1") })
        }
        val filter = PlaylistFilter("Sample")
        tasks.launchRead(pages.pageRead(1, filter))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2), calls)
        refreshed = true
        tasks.launchRefresh(pages.pageRead(1, filter))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 1, 2, 3), calls)
        assertEquals(8, filter.select(pages.content.videos).size)
        assertTrue(pages.content.videos.all { it.id.startsWith("true:") })
        assertFalse(tasks.refreshing || tasks.busy)
    }

    @Test fun shortFeedRetriesOnlyFailedPageWithinOriginalThreePageLimit() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { page ->
            calls.add(page)
            if (calls.size == 2) throw java.io.IOException("Offline")
            Page(videos = listOf(video("$page", "Sample", "1:00", "1")))
        }
        tasks.launchRead(pages.pageRead(1, PlaylistFilter()))
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.error != 0)
        assertEquals(1, pages.content.videos.size)
        tasks.retryOr { error("Missing retry") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 2, 3), calls)
        assertEquals(3, pages.number)
        assertEquals(0, tasks.error)
    }

    @Test fun singlePageReadsSkipFillAndFeedFillStopsOnDuplicates() = kotlinx.coroutines.test.runTest {
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { page ->
            calls.add(page)
            Page(videos = rows)
        }
        pages.pageRead(1, null).invoke()
        assertEquals(listOf(1), calls)
        assertFalse(pages.end)
        pages.pageRead(1, PlaylistFilter()).invoke()
        assertEquals(listOf(1, 1, 2), calls)
        assertTrue(pages.end)
        assertEquals(rows, pages.content.videos)
    }

    @Test fun submittedSearchStopsAtEightMatchesAndSkipsConcurrentRequests() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { page ->
            calls.add(page)
            Page(videos = (1..4).map { video("$page:$it", "Sample", "1:00", "1") })
        }
        pages.load(1)
        repeat(2) { pages.searchMore(tasks, PlaylistFilter("Sample")) }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2), calls)
        pages.searchMore(tasks, PlaylistFilter("Missing"))
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 3, 4, 5), calls)
    }

    @Test fun searchRetryKeepsRemainingBudgetAndStopsOnDuplicateResults() = kotlinx.coroutines.test.runTest {
        val tasks = Tasks(this)
        val calls = mutableListOf<Int>()
        val pages = ShelfPages { page ->
            calls.add(page)
            if (calls.size == 3) throw java.io.IOException("Offline")
            Page(videos = listOf(video(page.coerceAtMost(4).toString(), "Sample", "1:00", "1")))
        }
        pages.load(1)
        pages.searchMore(tasks, PlaylistFilter("Missing"))
        testScheduler.advanceUntilIdle()
        assertTrue(tasks.error != 0)
        tasks.retryOr { error("Expected retry") }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(1, 2, 3, 3, 4), calls)
        pages.searchMore(tasks, PlaylistFilter("Missing"))
        testScheduler.advanceUntilIdle()
        assertTrue(pages.end)
        assertEquals(listOf(1, 2, 3, 3, 4, 5), calls)
    }

    @Test fun filteredPaginationStopsAtFiveOrEarlierEnd() {
        val filter = PlaylistFilter("test")
        assertTrue(filter.shouldLoadMore(4, false))
        assertFalse(filter.shouldLoadMore(5, false))
        assertFalse(filter.shouldLoadMore(1, true))
        assertFalse(PlaylistFilter().shouldLoadMore(0, false))
    }
}
