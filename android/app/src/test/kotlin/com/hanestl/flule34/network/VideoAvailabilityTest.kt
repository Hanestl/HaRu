package com.hanestl.flule34.network

import com.hanestl.flule34.AvailabilityIndex
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VideoAvailabilityTest {
    private val han = Video(Site.HANIME, "42", "fixture", "/watch?v=42")
    private val rule = Video(Site.R34, "42", "fixture", "/video/42/sample/")
    private val playable = """<video src="/clip.mp4" height="720"></video>"""
    private val index = AvailabilityIndex()
    private fun api(answer: (Request) -> Response) = SiteApi(OkHttpClient.Builder()
        .addInterceptor { answer(it.request()) }.build(), index)
    private fun Request.reply(status: Int, html: String = "", customize: Response.Builder.() -> Unit = {}) =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
            .body(html.toResponseBody()).apply(customize).build()

    @Test fun probeIgnoresWarmDetailAndOriginalReadsCanRestoreTheVideo() = runBlocking {
        val calls = AtomicInteger()
        val api = api { request ->
            when (calls.incrementAndGet()) {
                2 -> {
                    assertTrue(request.cacheControl.noCache)
                    request.reply(410)
                }
                else -> request.reply(200, playable)
            }
        }
        val detail = api.detail(han)
        assertSame(detail, api.detail(han))
        assertTrue(api.checkAvailability(han))
        assertEquals(setOf(han.storageId), index.invalid.value)
        assertNull(api.cachedDetail(han))
        api.detail(han)
        assertEquals(3, calls.get())
        assertTrue(index.invalid.value.isEmpty())
    }

    @Test fun ordinaryMissingPageEvictsEverySlugButNotAnotherSiteWithTheSameId() = runBlocking {
        val api = api { request ->
            if ("removed" in request.url.pathSegments) request.reply(404, "Not Found")
            else request.reply(200, playable)
        }
        val old = api.detail(han)
        api.detail(rule)
        val failure = runCatching { api.detail(rule.copy(url = "/video/42/removed/")) }.exceptionOrNull()
        assertEquals(404, (failure as HttpFailure).status)
        assertEquals(setOf(rule.storageId), index.invalid.value)
        assertNull(api.cachedDetail(rule))
        assertSame(old, api.cachedDetail(han))
    }

    @Test fun challengesPermissionsAndTransientFailuresDoNotProveAnything() = runBlocking {
        val cases = listOf<(Request) -> Response>(
            { it.reply(403, "Not Found") }, { it.reply(401) }, { it.reply(429) }, { it.reply(503) },
            { it.reply(404, "<title>Just a moment...</title>") },
            { it.reply(410) { header("cf-mitigated", "challenge") } },
            { it.reply(404) { header("Retry-After", "60") } },
            { it.reply(404, "<form><input type=password></form>") },
            { it.reply(404, "<title>請先登入</title>") },
            { it.reply(404, "Private video") }, { it.reply(200, "No video source") },
            { it.reply(200, "<div class=comment>video deleted</div>") },
            { throw SocketTimeoutException("timeout") }, { throw IOException("offline") },
        )
        for (previous in listOf(false, true)) {
            index.report(han.storageId, previous, explicit = true)
            for ((i, failure) in cases.withIndex()) {
                val calls = AtomicInteger()
                val api = api { calls.incrementAndGet(); failure(it) }
                assertFalse("case $i", api.checkAvailability(han))
                assertEquals(1, calls.get())
                assertEquals(previous, han.storageId in index.invalid.value)
            }
        }
    }

    @Test fun anyMismatchedHopOrCanonicalDisqualifiesAResult() = runBlocking {
        for (url in listOf("https://example.invalid/watch?v=42", "https://hanime1.me/login",
            "https://hanime1.me/watch?v=41", "https://hanime1.me/watch?v=42&v=41")) {
            val api = api { req ->
                val redirect = Response.Builder().request(req.newBuilder().url(url).build())
                    .protocol(Protocol.HTTP_1_1).code(302).message("Redirect").build()
                req.reply(404) { priorResponse(redirect) }
            }
            assertFalse(api.checkAvailability(han))
            val html = "<link rel=canonical href=\"$url\">"
            assertFalse(api { it.reply(410, html) }.checkAvailability(han))
            assertTrue(index.invalid.value.isEmpty())
        }
        val api = api { it.reply(404) }
        for (url in listOf("/video/42/", "/video/42/video/", "/video/42/42/", "/video/42/slug/not-detail/",
            "/video/42/sample/?mode=async", "/video/43/sample/", "https://example.invalid/video/42/sample/")) {
            assertFalse(url, api.checkAvailability(rule.copy(url = url)))
        }
        assertTrue(index.invalid.value.isEmpty())
    }

    @Test fun publicCheckNeverTouchesAccountCookiesAndNeverWarmsPlayback() = runBlocking {
        val privateJar = object : okhttp3.CookieJar {
            override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> = error("account read")
            override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) = error("account write")
        }
        val signed = OkHttpClient.Builder().cookieJar(privateJar).build()
        val public = signed.publicChecks()
        assertSame(okhttp3.CookieJar.NO_COOKIES, public.cookieJar)
        assertFalse(public.followRedirects)
        assertFalse(public.retryOnConnectionFailure)
        assertSame(privateJar, signed.cookieJar)
        val api = SiteApi(signed.newBuilder().addInterceptor { chain ->
            chain.request().reply(200, playable)
        }.build())
        assertTrue(api.checkAvailability(han))
        assertNull(api.cachedDetail(han))
    }

    @Test fun public404WhenLoggedInIsNotProofOfRemoval() = runBlocking {
        index.hasAccount = { it == rule.site }
        val api = api { it.reply(404, "Not Found") }
        assertFalse(api.checkAvailability(rule))
        assertTrue(index.invalid.value.isEmpty())
        try { api.detail(rule); fail() } catch (_: HttpFailure) { Unit }
        assertEquals(setOf(rule.storageId), index.invalid.value)
    }

    @Test fun aStaleAccountCannotPublishAPositiveOrNegativeResult() = runBlocking {
        for (wasMissing in listOf(false, true)) {
            index.report(han.storageId, wasMissing, explicit = true)
            lateinit var api: SiteApi
            api = api {
                api.clearCache(Site.HANIME)
                if (wasMissing) it.reply(200, playable) else it.reply(404)
            }
            assertFalse(api.checkAvailability(han))
            assertEquals(wasMissing, han.storageId in index.invalid.value)
        }
    }

    @Test fun cancellingAProbeDoesNotPublishOrSwallowCancellation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val api = api { request ->
            started.complete(Unit)
            release.await(5, TimeUnit.SECONDS)
            request.reply(410)
        }
        val job = async { api.checkAvailability(han) }
        try {
            withTimeout(5_000) { started.await(); job.cancelAndJoin() }
        } finally {
            release.countDown()
        }
        assertTrue(job.isCancelled)
        assertTrue(index.invalid.value.isEmpty())
    }

    @Test fun onlyExplicitChangesInPrivateModeSurviveRestart() {
        var saved = setOf(rule.storageId)
        index.restore(saved, { true }) { saved = it }
        index.report(han.storageId, gone = true, explicit = false)
        assertEquals(setOf(han.storageId, rule.storageId), index.invalid.value)
        index.report(rule.storageId, gone = false, explicit = true)
        assertTrue(saved.isEmpty())
        index.report(han.storageId, gone = true, explicit = true)
        val restarted = AvailabilityIndex()
        restarted.restore(saved, { false }) { saved = it }
        assertEquals(setOf(han.storageId), restarted.invalid.value)
        restarted.report(han.storageId, gone = false, explicit = false)
        assertTrue(saved.isEmpty())
    }
}
