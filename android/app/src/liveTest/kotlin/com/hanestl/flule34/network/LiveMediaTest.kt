package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.player.chooseStream
import com.hanestl.flule34.player.preferredQuality
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveMediaTest {
    @Test fun ruleMediaHeader() = probe(Site.R34)
    @Test fun hanimeMediaHeader() = probe(Site.HANIME)

    private fun probe(site: Site) {
        assumeTrue(System.getenv("HARU_CHECK_MEDIA") == "1")
        val client = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
            .withSiteHeaders()
            .followRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(20, TimeUnit.SECONDS).build()
        var stage = "home"
        try {
            val api = SiteApi(client)
            val card = runBlocking { api.feed(site).firstOrNull() } ?: error("${site.name}: empty feed")
            stage = "detail"
            val detail = runBlocking { api.detail(card) }
            check(detail.video.site == site && detail.video.id == card.id)
            val quality = preferredQuality("1080p", "automatic", mobile = false)
            val stream = chooseStream(detail.streams, quality) ?: error("${site.name}: no source")
            val url = stream.url.toHttpUrlOrNull()
            check(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty())
            stage = "media"
            val request = Request.Builder().url(url).apply {
                for ((key, value) in stream.headers) {
                    if (key.lowercase() in setOf("referer", "origin", "user-agent")) header(key, value)
                }
                header("Range", "bytes=0-511")
                header("Accept-Encoding", "identity")
            }.build()
            val media = client.newBuilder().followRedirects(true).followSslRedirects(false)
                .addNetworkInterceptor { chain ->
                    val target = chain.request().url
                    if (!target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()) {
                        throw IOException("Invalid media redirect")
                    }
                    chain.proceed(chain.request())
                }.build()
            media.newCall(request).execute().use { response ->
                check(response.code == 206 || response.code == 200) { "${site.name}: media HTTP ${response.code}" }
                if (response.code == 206) {
                    check(response.header("Content-Range")?.startsWith("bytes 0-") == true) { "${site.name}: bad range" }
                }
                val bytes = response.peekBody(512L).bytes()
                val kind = when {
                    bytes.size >= 12 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp" -> "MP4"
                    bytes.decodeToString().trimStart().startsWith("#EXTM3U") -> "HLS"
                    bytes.decodeToString().contains("<MPD ") -> "DASH"
                    else -> error("${site.name}: unrecognized media header")
                }
                println("${site.name}: HTTP ${response.code}, $kind header, ${bytes.size} bytes inspected")
            }
        } catch (e: IOException) {
            throw AssertionError("${site.name} $stage: ${e.javaClass.simpleName}")
        } catch (e: IllegalArgumentException) {
            throw AssertionError("${site.name} $stage: invalid request")
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
