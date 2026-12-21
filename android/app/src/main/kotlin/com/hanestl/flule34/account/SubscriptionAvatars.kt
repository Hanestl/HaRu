package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.network.HttpFailure
import com.hanestl.flule34.network.VerificationRequired
import com.hanestl.flule34.network.getPage
import com.hanestl.flule34.network.resolvePage
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.Jsoup

private const val MAX_ENTRIES = 500
private const val WEEK = 7L * 24 * 60 * 60 * 1000
private const val BACKOFF = 60_000L
private val publicImage = Regex("""/contents/(?:avatars|models|members|users)/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_.-]+[.](?:jpg|jpeg|png|webp|gif|avif)""", RegexOption.IGNORE_CASE)

// An authenticated page may also contain signed or private links. Display those in memory only.
internal fun persistentAvatar(raw: String): Boolean {
    if (raw.length !in 1..1024) return false
    val url = raw.toHttpUrlOrNull() ?: return false
    val domain = Site.R34.base.removePrefix("https://")
    return url.isHttps && url.port == 443 && (url.host == domain || url.host.endsWith(".$domain")) &&
        url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
        url.toString() == raw && publicImage.matches(url.encodedPath)
}

// Persist only a hash of the public profile path and a public image address. No subscription
// response, user name, cookies, account ID or decoded bitmap is needed for the next session.
internal class SubscriptionAvatars(
    private val now: () -> Long = System::currentTimeMillis,
    private val file: File? = null,
    private val load: suspend (String) -> String,
) {
    constructor(client: OkHttpClient, file: File) : this(file = file, load = { path ->
        withContext(Dispatchers.IO) {
            val url = Site.R34.resolvePage(path)
            val doc = Jsoup.parse(client.getPage(url), url.toString())
            if (path.startsWith("/members/")) AccountParser.memberAvatar(doc) else AccountParser.modelAvatar(doc)
        }
    })

    private class Entry(val image: String, val checked: Long, val retryAt: Long = 0) {
        val persistable = persistentAvatar(image)
    }
    private val cache = LinkedHashMap<String, Entry>(32, .75f, true)
    private val disk = Mutex()
    private val slots = Semaphore(3)
    private val locks = Array(32) { Mutex() }
    private var warming: Job? = null
    private val author = Regex("""/(?:models/(?!\.{1,2}/)[a-zA-Z0-9_.~-]+|members/[0-9]+)/""")
    @Volatile private var pauseUntil = 0L
    @Volatile var generation = 0L
        private set

    private fun key(path: String) = MessageDigest.getInstance("SHA-256").digest(path.toByteArray())
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    // HaruApp reads this small bounded index on its startup IO thread before grids are visible.
    suspend fun restore() {
        val target = file ?: return
        val token = generation
        disk.withLock {
            val index = if (target.isFile) target else target.backup()
            if (index.length() !in 1L..600_000L || token != generation) return
            val saved = try {
                DataInputStream(index.inputStream().buffered()).use { input ->
                    val count = input.readInt()
                    if (count !in 0..MAX_ENTRIES) return
                    buildMap<String, Entry> {
                        repeat(count) {
                            val id = input.readUTF()
                            val url = input.readUTF()
                            val time = input.readLong()
                            if (id.length == 64 && persistentAvatar(url) && now() - time in 0L..4 * WEEK) {
                                put(id, Entry(url, time))
                            }
                        }
                    }
                }
            } catch (_: IOException) { return }
            synchronized(cache) { cache.putAll(saved) }
        }
    }

    private fun File.staging() = File(parentFile, "$name.tmp")
    private fun File.backup() = File(parentFile, "$name.bak")

    private fun publish(temp: File, index: File) {
        // Android replaces an existing file atomically. Windows File.renameTo does not;
        // preserve the previous index until the complete replacement is available.
        val backup = index.backup()
        if (temp.renameTo(index)) {
            if (backup.exists()) backup.delete()
            return
        }
        if (!index.isFile || (backup.exists() && !backup.delete()) || !index.renameTo(backup)) {
            temp.delete()
            return
        }
        if (temp.renameTo(index)) backup.delete() else {
            backup.renameTo(index)
            temp.delete()
        }
    }

    suspend fun diskBytes(): Long = withContext(Dispatchers.IO) {
        disk.withLock { file?.let { it.length() + it.staging().length() + it.backup().length() } ?: 0L }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        val batch = disk.withLock {
            val pending = synchronized(cache) { generation++; cache.clear(); warming }
            for (entry in listOfNotNull(file, file?.staging(), file?.backup())) {
                if (entry.exists() && !entry.delete()) throw IOException("Cannot clear avatar cache")
            }
            pending
        }
        // Clear the shared Coil caches only after an in-flight warm decode has stopped.
        batch?.cancelAndJoin()
        Unit
    }

    private suspend fun persist(token: Long) {
        val index = file ?: return
        withContext(Dispatchers.IO) {
            disk.withLock {
                if (token != generation) return@withLock
                // Take the snapshot under the disk lock so an older write can never win a race.
                val entries = synchronized(cache) { cache.filterValues { it.persistable } }
                val temp = index.staging()
                try {
                    DataOutputStream(temp.outputStream().buffered()).use { output ->
                        output.writeInt(entries.size)
                        entries.forEach { (id, entry) ->
                            output.writeUTF(id)
                            output.writeUTF(entry.image)
                            output.writeLong(entry.checked)
                        }
                    }
                    publish(temp, index)
                } catch (_: IOException) { temp.delete() } // A full cache must not break the list.
            }
        }
    }

    fun cached(path: String): String? {
        val id = key(path)
        return synchronized(cache) { cache[id]?.image?.ifBlank { null } }
    }

    // Limit the *input* to four rows: an empty/unsupported first screen must not turn
    // this into a profile scan. Do not take the foreground resolver locks during I/O.
    suspend fun preloadFirstScreen(
        items: List<CollectionItem>, columns: Int, current: () -> Boolean,
        profile: suspend (String) -> String, decode: suspend (String) -> Boolean,
    ) {
        val token = generation
        fun allowed() = token == generation && current() && now() >= pauseUntil
        try {
            coroutineScope {
                if (!allowed()) return@coroutineScope
                synchronized(cache) {
                    if (warming != null || token != generation) return@coroutineScope
                    warming = coroutineContext.job
                }
                try {
                    var changed = false
                    val decoded = mutableSetOf<String>()
                    for (item in items.take(if (columns == 2) 8 else 4).distinctBy { it.path }) {
                        ensureActive()
                        if (!allowed()) break
                        val path = item.path
                        if (!author.matches(path) || lockFor(path).isLocked) continue
                        val id = key(path)
                        val old = synchronized(cache) { cache[id] }
                        if (old != null && (!old.persistable || now() < old.retryAt)) continue
                        val fresh = old?.takeIf { now() - it.checked in 0L until WEEK }
                        val image = item.image.ifBlank { fresh?.image ?: profile(path) }
                        ensureActive()
                        if (!allowed() || !persistentAvatar(image)) continue
                        if (image !in decoded && !decode(image)) continue
                        decoded.add(image)
                        ensureActive()
                        if (!allowed() || image == fresh?.image) continue
                        synchronized(cache) {
                            // A visible request, invalidation or refresh always wins this race.
                            if (token == generation && cache[id] === old && !lockFor(path).isLocked) {
                                put(id, Entry(image, now()))
                                changed = true
                            }
                        }
                    }
                    if (changed && allowed()) persist(token)
                } finally {
                    synchronized(cache) { warming = null }
                }
            }
        } catch (e: CancellationException) {
            // A cache clear only cancels this batch, not the parent idle scheduler.
            currentCoroutineContext().ensureActive()
            if (token == generation) throw e
        }
    }

    private fun lockFor(path: String) = locks[path.hashCode().ushr(1) % locks.size]

    private fun put(id: String, entry: Entry) {
        cache[id] = entry
        if (cache.size > MAX_ENTRIES) cache.remove(cache.keys.first())
    }

    suspend fun resolve(
        item: CollectionItem, broken: String? = null, token: Long = generation,
        canReplace: suspend (String) -> Boolean = { true },
    ): String {
        val path = item.path
        if (!author.matches(path) || token != generation) return ""
        val id = key(path)
        return lockFor(path).withLock {
            val old = synchronized(cache) { cache[id] }
            val previous = old?.image.orEmpty()
            val supplied = item.image.takeIf { it.isNotBlank() && broken == null }
            if (old != null && (now() < old.retryAt || (previous.isNotEmpty() && previous != broken &&
                    (supplied == null || supplied == previous) && now() - old.checked in 0L until WEEK))) {
                return@withLock previous
            }
            slots.withPermit {
                if (token != generation) return@withPermit ""
                if (supplied == null && now() < pauseUntil) return@withPermit previous
                val candidate = try {
                    val url = supplied ?: load(path)
                    url.takeIf { it.isNotBlank() && it != broken &&
                        (previous.isEmpty() || it == previous || canReplace(it)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is VerificationRequired || (e is HttpFailure && e.status in setOf(403, 429, 503))) {
                        pauseUntil = now() + maxOf(BACKOFF, (e as? HttpFailure)?.retryAfterMs ?: 0L)
                    }
                    null
                }
                currentCoroutineContext().ensureActive()
                val entry = if (candidate == null) Entry(previous, old?.checked ?: 0L, now() + BACKOFF)
                    else Entry(candidate, now())
                synchronized(cache) {
                    if (token != generation) return@withPermit ""
                    put(id, entry)
                }
                if (candidate != null && (entry.persistable || old?.persistable == true)) persist(token)
                if (token == generation) entry.image else ""
            }
        }
    }
}
