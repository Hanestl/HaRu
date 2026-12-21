package com.hanestl.flule34.network

import com.hanestl.flule34.Detail
import com.hanestl.flule34.AvailabilityIndex
import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import com.hanestl.flule34.account.AccountParser
import com.hanestl.flule34.account.CollectionItem
import com.hanestl.flule34.account.Profile
import com.hanestl.flule34.account.Shelf
import com.hanestl.flule34.account.pagePath
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.TimeUnit

class SiteApi internal constructor(val client: OkHttpClient, private val availability: AvailabilityIndex) {
    constructor(client: OkHttpClient) : this(client, AvailabilityIndex())

    fun parseVideos(site: Site, html: String, url: String = site.base): List<Video> {
        val root = Jsoup.parse(html, url)
        return when (site) {
            Site.R34 -> ruleVideos(root)
            Site.HANIME -> hanimeVideos(root)
        }
    }

    suspend fun feed(
        site: Site, query: String = "", page: Int = 1, filters: Map<String, String> = emptyMap(),
    ): List<Video> = feedPage(site, query, page, filters).videos

    internal suspend fun feedPage(
        site: Site, query: String, page: Int, filters: Map<String, String>,
    ): FeedPage = withContext(Dispatchers.IO) {
        val url = feedUrl(site, query, page, filters)
        val body = client.getPageOrEnd(url, page)
        val root = Jsoup.parse(body.orEmpty(), url.toString())
        val result = when (site) {
            Site.R34 -> ruleFeedPage(root, filters)
            Site.HANIME -> FeedPage(hanimeVideos(root))
        }
        // A 404 after the first page or rows hidden by local thresholds are valid empty results.
        if (body != null && result.videos.isEmpty() && result.rawIds.isNullOrEmpty() && !isEmptyFeed(site, root)) {
            throw UnrecognizedFeed(site)
        }
        result
    }

    internal suspend fun hanimeSubscribers(id: String): Long? = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[0-9]+")))
        val url = Site.HANIME.resolvePage("/user/$id")
        val doc = Jsoup.parse(client.getPage(url), url.toString())
        AccountParser.hanimeSubscribers(doc)
    }

    internal suspend fun uploaderProfile(id: String): Profile = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[0-9]+")))
        val url = Site.R34.resolvePage("/members/$id/")
        val doc = Jsoup.parse(client.getPage(url), url.toString())
        if (doc.selectFirst("#rdp-name, .ma-hero__id h1, .channel_logo h2.title") == null) {
            throw IOException("Missing uploader profile")
        }
        AccountParser.memberProfile(doc, id)
    }

    internal suspend fun uploaderVideos(id: String, page: Int): List<Video> = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[0-9]+")))
        val member = CollectionItem(id, "", "/members/$id/")
        val path = pagePath(Site.R34, "", Shelf.FOLLOWING, page, member, "latest")
        val url = Site.R34.resolvePage(path)
        parseVideos(Site.R34, client.getPage(url, page), url.toString())
    }

    suspend fun homeSections(): List<HomeSection> = withContext(Dispatchers.IO) {
        val url = Site.HANIME.resolvePage("/")
        sections(Jsoup.parse(client.getPage(url), url.toString()))
    }

    suspend fun directory(kind: String, page: Int = 1, path: String = ""): List<DiscoveryItem> = withContext(Dispatchers.IO) {
        require(page > 0)
        if (kind == "channel" && page > 1) return@withContext emptyList()
        val url = directoryUrl(kind, page, path)
        discovery(Jsoup.parse(client.getPage(url, page), url.toString()), kind)
    }

    suspend fun suggestions(query: String, kind: String = "tag"): List<DiscoveryItem> = withContext(Dispatchers.IO) {
        if (query.trim().length < 2 || kind == "channel") return@withContext emptyList()
        val url = Site.R34.resolvePage("/${segment(kind)}_json.php").newBuilder()
        if (kind != "model") url.addQueryParameter("id", "true")
        url.addQueryParameter("q", query.trim())
        parseSuggestions(client.getPage(url.build()), kind)
    }

    private data class CacheEntry(val data: Detail, val saved: Long = System.nanoTime())
    private val details = LinkedHashMap<HttpUrl, CacheEntry>(100, 0.75f, true)
    private val locks = Array(64) { Mutex() }
    private val generations = LongArray(Site.entries.size)

    fun clearCache(site: Site? = null) = synchronized(details) {
        if (site == null) {
            for (index in generations.indices) generations[index]++
            details.clear()
        } else {
            generations[site.ordinal]++
            details.entries.removeAll { it.value.data.video.site == site }
        }
    }

    private fun CacheEntry.isFresh() = System.nanoTime() - saved in 0L until TimeUnit.MINUTES.toNanos(5)

    internal fun isFreshDetail(item: Detail): Boolean {
        val url = runCatching { detailUrl(item.video) }.getOrNull() ?: return false
        return synchronized(details) {
            val entry = details[url] ?: return@synchronized false
            entry.data === item && entry.isFresh() && item.video.storageId !in availability.invalid.value
        }
    }

    // A warm screen can paint immediately. load() still refreshes expired entries under its lock.
    internal fun cachedDetail(video: Video): Detail? {
        val url = runCatching { detailUrl(video) }.getOrNull() ?: return null
        return synchronized(details) { details[url]?.data?.takeIf { it.video.site == video.site && it.video.id == video.id } }
    }

    internal fun markDetailStale(site: Site) = synchronized(details) {
        generations[site.ordinal]++
        for (entry in details.entries) {
            val snapshot = entry.value
            if (snapshot.data.video.site == site) {
                entry.setValue(snapshot.copy(saved = System.nanoTime() - TimeUnit.MINUTES.toNanos(5)))
            }
        }
    }

    suspend fun detail(video: Video): Detail = checkNotNull(load(video, refresh = false))
    suspend fun refreshDetail(video: Video): Detail = checkNotNull(load(video, refresh = true))

    private val probes by lazy { client.publicChecks() }

    internal suspend fun checkAvailability(video: Video): Boolean = try {
        inspectPublic(video, explicit = true)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        false
    }

    // Return only public metadata. Anonymous streams must never reach the playback cache.
    internal suspend fun inspectPublic(video: Video, explicit: Boolean): Video? =
        load(video, refresh = true, probe = true, explicit = explicit)?.video

    // Only a confirmed missing probe returns null. Unknown or restricted pages throw.
    private suspend fun load(video: Video, refresh: Boolean, probe: Boolean = false,
        explicit: Boolean = false): Detail? = withContext(Dispatchers.IO) {
        val url = detailUrl(video)
        if (probe && !video.matchesDetail(url)) throw IOException("Unconfirmed detail address")
        val key = video.storageId
        locks[key.hashCode() and (locks.size - 1)].withLock {
            val version = synchronized(details) {
                val entry = details[url]
                if (!refresh && entry != null && key !in availability.invalid.value &&
                    entry.isFresh()) {
                    return@withContext entry.data
                }
                generations[video.site.ordinal]
            }
            if (probe && !explicit && availability.privateBrowsing()) throw IOException("Private browsing")
            val page = (if (probe) probes else client).fetchPage(url, probe = probe)
            val doc = Jsoup.parse(page.body, url.toString())
            val trusted = video.trustedDetail(url, page, doc)
            val result = when {
                page.isSuccessful -> parseDetail(video, doc).also {
                    if (it.streams.isEmpty()) {
                        if (probe && doc.selectFirst("form:has(input[type=password])") != null) throw HttpFailure(401)
                        throw IOException("No video source")
                    }
                }
                trusted && video.confirmedMissing(page, doc) -> null
                else -> throw HttpFailure(page.code, retryAfterMs(page.headers["Retry-After"]))
            }
            currentCoroutineContext().ensureActive()
            synchronized(details) {
                // A result from a previous account cannot change either the cache or the badge.
                val current = generations[video.site.ordinal] == version
                if (probe && (!current || !trusted || !explicit && availability.privateBrowsing())) {
                    throw IOException("Unconfirmed video")
                }
                // A signed-in viewer may be allowed to watch a private video hidden behind a public 404.
                if (probe && page.code == 404 && availability.hasAccount(video.site)) {
                    throw IOException("Unconfirmed public visibility")
                }
                if (current) {
                    if (result == null) {
                        details.entries.removeAll { it.value.data.video.storageId == key }
                    } else if (!probe) {
                        details[url] = CacheEntry(result)
                        if (details.size > 100) details.remove(details.keys.first())
                    }
                    if (trusted) availability.report(key, gone = result == null, explicit = explicit)
                }
            }
            if (result == null && !probe) throw HttpFailure(page.code)
            result
        }
    }
}
