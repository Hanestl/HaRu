package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.VerificationRequired
import com.hanestl.flule34.network.getPage
import com.hanestl.flule34.network.resolvePage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.jsoup.Jsoup

// Only the public profile URL and its image are cached; never retain pages or account data.
internal class SubscriptionAvatars(
    private val now: () -> Long = System::currentTimeMillis,
    private val load: suspend (String) -> String,
) {
    constructor(client: OkHttpClient) : this(load = { path ->
        withContext(Dispatchers.IO) {
            val url = Site.R34.resolvePage(path)
            val doc = Jsoup.parse(client.getPage(url), url.toString())
            if (path.startsWith("/members/")) AccountParser.memberAvatar(doc) else AccountParser.modelAvatar(doc)
        }
    })

    private data class Entry(val image: String, val expires: Long)
    private val cache = LinkedHashMap<String, Entry>(32, .75f, true)
    private val slots = Semaphore(3)
    // Matching paths wait on the same lock, without keeping an unbounded map of jobs.
    private val locks = Array(32) { Mutex() }
    private val author = Regex("""/(?:models/(?!\.{1,2}/)[a-zA-Z0-9_.~-]+|members/[0-9]+)/""")
    @Volatile private var pauseUntil = 0L

    fun cached(path: String): String? = synchronized(cache) {
        cache[path]?.takeIf { now() < it.expires }?.image
    }

    suspend fun resolve(item: CollectionItem): String {
        if (item.image.isNotBlank()) return item.image
        val path = item.path
        if (!author.matches(path)) return ""
        return locks[path.hashCode().ushr(1) % locks.size].withLock {
            cached(path)?.let { return@withLock it }
            slots.withPermit {
                if (now() < pauseUntil) return@withPermit ""
                val image = try {
                    load(path)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is VerificationRequired || (e is HttpFailure && e.status in setOf(403, 429, 503))) {
                        pauseUntil = now() + maxOf(60_000L, (e as? HttpFailure)?.retryAfterMs ?: 0L)
                    }
                    ""
                }
                synchronized(cache) {
                    cache[path] = Entry(image, now() + if (image.isBlank()) 60_000L else 3_600_000L)
                    if (cache.size > 500) cache.remove(cache.keys.first())
                }
                image
            }
        }
    }
}
