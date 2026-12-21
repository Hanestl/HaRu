package com.hanestl.flule34.player

import com.hanestl.flule34.Video
import com.hanestl.flule34.network.*
import com.hanestl.flule34.storage.storageId
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.Jsoup

// Never derive this client from the signed-in app client. No WebView cookies, credential
// refresh, shared HTTP cache or account-specific detail/availability state.
internal fun publicPreloadClient() = OkHttpClient.Builder()
    .withSiteHeaders()
    .cookieJar(CookieJar.NO_COOKIES)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .callTimeout(12, TimeUnit.SECONDS)
    .addNetworkInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            request.header("Cookie") != null || request.header("Authorization") != null) {
            throw IOException("Not a public preload request")
        }
        chain.proceed(request)
    }.build()

// Only return a bounded prefix. Neither anonymous success nor failure is a result for
// the real user: the selected item must still pass the normal signed-in detail flow.
internal class PublicPreload(private val client: OkHttpClient = publicPreloadClient()) {
    init { require(client.cookieJar === CookieJar.NO_COOKIES && client.cache == null) }
    private val pages = client.newBuilder().followRedirects(false).build()

    suspend fun warm(video: Video, quality: String, metered: Boolean, owner: String?): NextHead? =
        withContext(Dispatchers.IO) {
            val url = detailUrl(video)
            if (!video.matchesDetail(url)) return@withContext null
            val page = pages.fetchPage(url, probe = true)
            if (!page.isSuccessful) return@withContext null
            val doc = Jsoup.parse(page.body, url.toString())
            if (!video.trustedDetail(url, page, doc)) return@withContext null
            val streams = parseDetail(video, doc).streams
            val stream = chooseStream(streams, quality) ?: return@withContext null
            val media = stream.url.toHttpUrlOrNull() ?: return@withContext null
            if (!media.isHttps || media.username.isNotEmpty() || media.password.isNotEmpty() ||
                stream.headers != mediaHeaders(video.site)) return@withContext null
            ensureActive()
            val data = readMediaHead(client, stream, headLimit(metered)) ?: return@withContext null
            NextHead(video.storageId, owner, stream, data)
        }
}
