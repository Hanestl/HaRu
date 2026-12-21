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
import org.junit.Test

// Explicit opt-in only. Never use the Android WebView cookie store or log page data.
class LiveFeedTest {
    @Test fun ruleFeed() = checkFeed(Site.R34)
    @Test fun hanimeFeed() = checkFeed(Site.HANIME)
    @Test fun ruleSearchPages() = checkFeed(Site.R34, "3D")
    @Test fun hanimeSearchPages() = checkFeed(Site.HANIME, "3D")
    @Test fun ruleDetailSources() = checkDetail(Site.R34)
    @Test fun hanimeDetailSources() = checkDetail(Site.HANIME)

    // Contrast release order with upload order using the same public artist, without
    // credentials, per-video reads or assumptions about a fixed number of pages.
    @Test fun artistDefaultOrderAndLastPage() = anonymous(Site.HANIME) { api ->
        val name = "PIXY"
        suspend fun request(page: Int, sort: String? = null) = api.feedPage(Site.HANIME, name, page,
            if (sort == null) emptyMap() else mapOf("sort" to sort))
        val first = request(1)
        val ids = first.videos.map { it.id }
        check(ids.isNotEmpty() && !first.end)
        check(request(1, "最新上市").videos.map { it.id } == ids)
        check(request(1, "最新上傳").videos.map { it.id } != ids)
        val seen = ids.toMutableSet()
        for (i in 2..5) {
            val next = request(i)
            check(next.videos.isNotEmpty() && seen.addAll(next.videos.map { it.id }))
            if (next.end) {
                check(request(i + 1).videos.isEmpty())
                println("Checked default order, $i pages, ${seen.size} unique IDs and empty page")
                return@anonymous
            }
        }
        error("Artist pagination did not reach a verified end within the probe limit")
    }

    private fun checkDetail(site: Site) = anonymous(site) { api ->
        val card = api.feed(site).firstOrNull() ?: error("${site.name}: no detail candidate")
        val detail = api.detail(card)
        check(detail.video.site == site && detail.video.id == card.id && detail.video.title.isNotBlank()) {
            "${site.name}: inconsistent detail metadata"
        }
        val policies = listOf(
            preferredQuality("1080p", "automatic", mobile = false),
            preferredQuality("1080p", "automatic", mobile = true),
            preferredQuality("1080p", "dataSaver", mobile = false),
            preferredQuality("1080p", "dataSaver", mobile = true),
            "auto",
        )
        for (quality in policies) {
            val selected = chooseStream(detail.streams, quality)
            val url = selected?.url?.toHttpUrlOrNull()
            check(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()) {
                "${site.name}: no eligible HTTPS source selected for $quality"
            }
        }
        println("${site.name} detail: ${detail.streams.size} sources, ${policies.size} selections checked")
    }

    private fun checkFeed(site: Site, query: String = "") = anonymous(site) { api ->
        val pages = if (query.isEmpty()) 1 else 2
        val seen = mutableSetOf<String>()
        for (page in 1..pages) {
            val label = "${site.name} ${if (query.isEmpty()) "home" else "search"} page $page"
            val videos = try {
                api.feed(site, query, page)
            } catch (e: IOException) {
                throw failure(label, e)
            }
            check(videos.isNotEmpty()) { "$label: empty page or changed markup" }
            check(videos.all { it.site == site && it.id.isNotBlank() && it.title.isNotBlank() }) {
                "$label: missing card fields"
            }
            val ids = videos.map { it.id }.toSet()
            check(ids.size == videos.size) { "$label: duplicate IDs" }
            val added = ids.count { seen.add(it) }
            check(added > 0) { "$label: no new IDs" }
            println("$label: ${videos.size} cards, $added new")
        }
    }

    private fun failure(label: String, error: IOException): AssertionError {
        val reason = when (error) {
            is VerificationRequired -> "verification required"
            is HttpFailure -> "HTTP ${error.status}"
            else -> error.javaClass.simpleName
        }
        return AssertionError("$label: $reason")
    }

    private fun anonymous(site: Site, check: suspend (SiteApi) -> Unit) {
        val client = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .withSiteHeaders()
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
        try {
            runBlocking { check(SiteApi(client)) }
        } catch (e: IOException) {
            throw failure("${site.name} detail", e)
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
