package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class SiteApiTest {
    @Test fun transportFailuresDoNotRequestSiteVerification() {
        assertEquals(LoadIssue.SECURE, javax.net.ssl.SSLHandshakeException("interrupted").loadIssue())
        assertEquals(LoadIssue.SECURE, javax.net.ssl.SSLPeerUnverifiedException("invalid").loadIssue())
        assertEquals(LoadIssue.TIMEOUT, java.net.SocketTimeoutException().loadIssue())
        assertEquals(LoadIssue.UNREACHABLE, java.net.UnknownHostException().loadIssue())
        assertEquals(LoadIssue.UNREACHABLE, java.net.ConnectException().loadIssue())
        assertEquals(LoadIssue.VERIFY, VerificationRequired("https://example.invalid").loadIssue())
        assertEquals(LoadIssue.GENERIC, HttpFailure(503).loadIssue())
        assertEquals(LoadIssue.VERIFY, com.hanestl.flule34.account.AccountError(
            com.hanestl.flule34.R.string.account_verify).loadIssue())
        assertEquals(LoadIssue.GENERIC, com.hanestl.flule34.account.AccountError(
            com.hanestl.flule34.R.string.account_failure).loadIssue())
    }

    @Test fun rulePagePathsAndAsyncSearch() {
        assertEquals("/latest-updates/", feedUrl(Site.R34, "", 1, emptyMap()).encodedPath)
        val home = feedUrl(Site.R34, "", 2, mapOf("path" to "/top-rated/", "duration_from" to "120"))
        assertEquals("/top-rated/2/", home.encodedPath)
        assertEquals("120", home.queryParameter("duration_from"))
        val query = "中文/abc &x"
        assertEquals(query, feedUrl(Site.R34, query, 1, emptyMap()).pathSegments[1])
        val search = feedUrl(Site.R34, query, 3, mapOf("tag_ids" to "all,1,2", "minRating" to "80"))
        assertEquals("/search/", search.encodedPath)
        assertEquals(query, search.queryParameter("q"))
        assertEquals("custom_list_videos_videos_list_search", search.queryParameter("block_id"))
        assertEquals("3", search.queryParameter("from_videos"))
        assertEquals("all,1,2", search.queryParameter("tag_ids"))
        assertNull(search.queryParameter("minRating"))
        assertEquals("/models/2/", directoryUrl("model", 2, "").encodedPath)
        assertEquals("list_tags_tags_list", directoryUrl("tag", 2, "").queryParameter("block_id"))
    }

    @Test fun hanimeRepeatedValuesStayDistinct() {
        val request = feedUrl(Site.HANIME, "", 2, mapOf("tags[]" to "A+B|C&D", "brands[]" to "A|B", "broad" to "on"))
        assertEquals("/search", request.encodedPath)
        assertEquals(listOf("A+B", "C&D"), request.queryParameterValues("tags[]"))
        assertEquals(listOf("A", "B"), request.queryParameterValues("brands[]"))
        assertEquals("on", request.queryParameter("broad"))
        assertEquals("", request.queryParameter("query"))
        assertEquals("2", request.queryParameter("page"))
    }

    @Test(expected = IllegalArgumentException::class) fun foreignPageRejected() {
        feedUrl(Site.R34, "", 1, mapOf("path" to "//example.org/"))
    }

    @Test fun challengeIsNotAnEmptyResult() {
        assertTrue(isChallenge("<title>Just a moment...</title>"))
        assertFalse(isChallenge("<script>var s = 'Cloudflare';</script><div>Search</div>"))
        assertEquals(2000L, retryAfterMs("2"))
        assertEquals(3000L, retryAfterMs("Thu, 01 Jan 1970 00:00:03 GMT", 0))
        assertNull(retryAfterMs("bad"))
    }

    private fun mock(handler: () -> Pair<Int, String>): SiteApi = SiteApi(OkHttpClient.Builder()
        .addInterceptor { chain ->
            val (code, body) = handler()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").header("Retry-After", "0").body(body.toResponseBody()).build()
        }.build())

    @Test fun localThresholdsKeepSourceIdsDistinctFromVisibleCardsAndRealEnd() = runBlocking {
        val api = mock { 200 to """
            <div class="item thumb"><a href="/video/1/one/"></a>
              <div class="thumb_info"><span class="rating">83% (12)</span></div></div>
            <div class="item thumb"><a href="/video/2/two/"></a>
              <div class="thumb_info"><span class="rating">95% (3)</span></div></div>
            <div class="item thumb"><a href="/video/bad/invalid/"></a></div>
        """.trimIndent() }
        val rating = mapOf("minRating" to "90")
        val votes = mapOf("minRatingVotes" to "10")
        assertEquals("2", api.feed(Site.R34, filters = rating).single().id)
        assertEquals("1", api.feed(Site.R34, filters = votes).single().id)
        val filtered = api.feedPage(Site.R34, "", 1, rating + votes)
        assertTrue(filtered.videos.isEmpty())
        assertEquals(setOf("1", "2"), filtered.rawIds)
        val end = mock { 404 to "" }.feedPage(Site.R34, "", 2, rating + votes)
        assertTrue(end.videos.isEmpty())
        assertEquals(emptySet<String>(), end.rawIds)
    }

    @Test fun retryAndEndOfPagination() = runBlocking {
        var attempts = 0
        val api = mock { if (++attempts == 1) 502 to "" else 404 to "" }
        assertTrue(api.feed(Site.R34, page = 2).isEmpty())
        assertEquals(2, attempts)
        assertTrue(runCatching { api.feed(Site.R34) }.exceptionOrNull() is HttpFailure)
        val verify = mock { 200 to "<title>Just a moment...</title>" }
        assertTrue(runCatching { verify.feed(Site.HANIME) }.exceptionOrNull() is VerificationRequired)
    }

    @Test fun validEmptyFeedsAreDifferentFromMalformedSuccessResponses() = runBlocking {
        val empty = listOf(
            Site.R34 to """<div id="custom_list_videos_videos_list_search_items" class="thumbs"></div>""",
            Site.R34 to "<div>No videos found</div>",
            Site.HANIME to """<div class="search-rows-wrapper">沒有找到相關影片</div>""",
            Site.HANIME to """<div class="home-rows-videos-wrapper"></div>""",
        )
        for ((site, html) in empty) assertTrue(mock { 200 to html }.feed(site, "term").isEmpty())
        for (site in Site.entries) {
            assertTrue(mock { 404 to "Not Found" }.feed(site, page = 2).isEmpty())
            for (html in listOf("", "<h1>Maintenance</h1>", "<article>new card layout</article>")) {
                for (number in 1..2) {
                    val failure = runCatching { mock { 200 to html }.feed(site, page = number) }.exceptionOrNull()
                    assertTrue(failure is UnrecognizedFeed)
                }
            }
        }
    }

    @Test fun unparseableCardsDoNotEndPagination() = runBlocking {
        val changed = listOf(
            Site.R34 to """<div class="thumbs"><article><a href="/video/123/new/">Video</a></article></div>""",
            Site.HANIME to """<div class="search-rows-wrapper"><a href="/watch?new=123">Video</a></div>""",
        )
        for ((site, html) in changed) {
            assertTrue(runCatching { mock { 200 to html }.feed(site, page = 2) }.exceptionOrNull() is UnrecognizedFeed)
        }
    }

    @Test fun boundedReadChecksActualBytesAndForwardsErrorsToCaller() = runBlocking {
        val request = Request.Builder().url("https://example.invalid/").build()
        fun call(length: Long) = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("test").body(Buffer().writeUtf8("视频").asResponseBody(contentLength = length)).build()
        }.build().newCall(request)
        assertEquals("视频", call(-1).readPage(maxBytes = 6).body)
        assertEquals("视频", call(6).execute().use(::PageResponse).body)
        for (length in listOf(-1L, 2L, 6L)) {
            assertTrue(runCatching { call(length).readPage(5) }.exceptionOrNull() is IOException)
        }
        assertTrue(runCatching { call(9_000_000).execute().use(::PageResponse) }.exceptionOrNull() is IOException)
    }

    @Test fun clearingOneSiteKeepsOtherSiteCached() = runBlocking {
        val count = AtomicInteger()
        val api = mock { 200 to """<video src="/clip-${count.incrementAndGet()}.mp4" height="720"></video>""" }
        val video = Video(Site.HANIME, "100", "test", "")
        val cached = api.detail(video)
        api.clearCache(Site.R34)
        assertSame(cached, api.detail(video))
        assertEquals(1, count.get())
        api.clearCache(Site.HANIME)
        assertNotEquals(cached.streams, api.detail(video).streams)
        assertEquals(2, count.get())
    }

    @Test fun staleDetailsStayVisibleUntilRefreshButNeverSurviveSignOut() = runBlocking {
        val count = AtomicInteger()
        val api = mock { 200 to """<video src="/clip-${count.incrementAndGet()}.mp4" height="720"></video>""" }
        val video = Video(Site.HANIME, "100", "test", "")
        assertNull(api.cachedDetail(video))
        val initial = api.detail(video)
        api.markDetailStale(Site.HANIME)
        assertSame(initial, api.cachedDetail(video))
        assertEquals(1, count.get())
        val updated = api.detail(video)
        assertNotEquals(initial.streams, updated.streams)
        assertSame(updated, api.cachedDetail(video))
        api.clearCache(Site.HANIME)
        assertNull(api.cachedDetail(video))
    }

    @Test fun staleResponseCannotRefillClearedSiteCache() = runBlocking {
        val count = AtomicInteger()
        lateinit var api: SiteApi
        api = mock {
            val index = count.incrementAndGet()
            if (index == 1) api.clearCache(Site.HANIME)
            200 to """<video src="/clip-$index.mp4" height="720"></video>"""
        }
        val video = Video(Site.HANIME, "100", "test", "")
        api.detail(video)
        api.detail(video)
        assertEquals(2, count.get())
    }

    @Test fun detailDeduplicatesAndInvalidates() = runBlocking {
        val count = AtomicInteger()
        val api = mock { 200 to """<video src="/clip-${count.incrementAndGet()}.mp4" height="720"></video>""" }
        val video = Video(Site.HANIME, "100", "test", "")
        val results = List(4) { async { api.detail(video) } }.awaitAll()
        assertEquals(1, results.distinct().size)
        assertEquals(1, count.get())
        api.refreshDetail(video)
        api.clearCache()
        api.detail(video)
        assertEquals(3, count.get())
    }
}
