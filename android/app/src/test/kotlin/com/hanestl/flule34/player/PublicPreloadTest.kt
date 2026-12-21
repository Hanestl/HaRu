package com.hanestl.flule34.player

import com.hanestl.flule34.*
import com.hanestl.flule34.network.SiteApi
import kotlinx.coroutines.runBlocking
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class PublicPreloadTest {
    private val items = listOf(Video(Site.HANIME, "42", "", "/watch?v=42"),
        Video(Site.R34, "42", "", "/video/42/sample/"))
    private val html = "<video src='/public.mp4' height='720'></video>"
    private fun Request.response(status: Int, text: String) = Response.Builder()
        .request(this).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
        .body(text.toResponseBody()).build()

    @Test fun separateTransportAndNormalOpenForBothSites() = runBlocking {
        val client = publicPreloadClient()
        assertSame(CookieJar.NO_COOKIES, client.cookieJar)
        assertNull(client.cache)
        assertFalse(client.followSslRedirects)
        assertFalse(client.retryOnConnectionFailure)
        val requests = mutableListOf<Request>()
        val preloader = PublicPreload(client.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            request.response(200, if (request.header("Range") == null) html else "0000ftypisom")
        }.build())
        var opened = 0
        val api = SiteApi(OkHttpClient.Builder().addInterceptor { chain ->
            opened++
            chain.request().response(200, html)
        }.build())
        for (item in items) {
            requests.clear()
            val next = requireNotNull(preloader.warm(item, "720p", true, "owner"))
            assertEquals(2, requests.size)
            assertTrue(requests.all { it.header("Cookie") == null && it.header("Authorization") == null })
            assertTrue(requests.first().cacheControl.noStore)
            assertEquals("bytes=0-524287", requests.last().header("Range"))
            assertNull(api.cachedDetail(item))
            val stream = api.detail(item).streams.first()
            assertNotNull(next.match(item, "owner", stream))
            assertNull(next.match(item, "other", stream))
            assertNull(next.match(item, "owner", stream.copy(url = stream.url + "?new")))
        }
        assertEquals(2, opened)
    }

    @Test fun loginRedirectRestrictedContentOrDifferentVideoAbandonsPreload() = runBlocking {
        var count = 0
        for ((code, page) in listOf(302 to "", 401 to "", 403 to "", 404 to "", 410 to "", 429 to "",
                200 to "<link rel=canonical href='/watch?v=99'>$html")) {
            val p = PublicPreload(publicPreloadClient().newBuilder().addInterceptor { chain ->
                count++
                chain.request().response(code, page)
            }.build())
            for (item in items) assertNull(p.warm(item, "720p", false, null))
        }
        assertEquals(14, count)
    }
}
