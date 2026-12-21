package com.hanestl.flule34

import com.hanestl.flule34.account.*
import com.hanestl.flule34.feed.Listing
import com.hanestl.flule34.network.DiscoveryItem
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val LISTING_LIFETIME = 180_000L
// Only a visible public home can borrow an expired head while revalidating page one.
internal const val HOME_PREVIEW_LIFETIME = 30 * 60_000L
internal const val DIRECTORY_LIFETIME = 86_400_000L

internal object PageSnapshots {
    @Volatile internal var store: PageSnapshotStore? = null
        private set

    fun initialize(app: HaruApp) {
        val disk = PageSnapshotStore(File(app.cacheDir, "page-heads-v1"),
            owner = { app.prefs.getString("account_${it.name}_id", null) },
            privateMode = { app.prefs.getBoolean(PRIVATE_MODE, false) })
        disk.restore()
        store = disk
        libraryCache.snapshots = disk
    }

    suspend fun clear() {
        Site.entries.forEach { libraryCache.invalidate(it) }
        store?.clear()
    }

    suspend fun diskBytes(): Long = store?.diskBytes() ?: 0L

    fun fillMissing(video: Video): Video {
        if (video.title.isNotBlank() && video.thumbnail.isNotBlank()) return video
        val row = store?.publicCard(video.site, video.id) ?: return video
        return video.copy(title = video.title.ifBlank { row.title },
            thumbnail = video.thumbnail.ifBlank { row.thumbnail }, duration = video.duration.ifBlank { row.duration })
    }
}

internal data class PageHead(
    val content: Page = Page(), val directory: List<DiscoveryItem> = emptyList(),
    val number: Int = 1, val end: Boolean = false, val saved: Long = 0,
)

// Key material (including the account id) never leaves memory. Sessions are still
// mandatory for the live ShelfCache. A process restart creates a new navigation UUID.
private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

internal class PageSnapshotStore(
    private val dir: File, private val owner: (Site) -> String?, private val privateMode: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
) {
    private val io = Mutex()
    private val rows = linkedMapOf<String, PageHead>()
    private val owners = mutableMapOf<Site, Pair<String?, String>>()
    private val epoch = MutableStateFlow(0L)
    val generations = epoch.asStateFlow()
    val generation get() = epoch.value

    private fun prefix(site: Site): String {
        val user = owner(site)
        val hash = owners[site]?.takeIf { it.first == user }?.second ?:
            digest(user?.let { "member:$it" } ?: "guest").also { owners[site] = user to it }
        return "${site.name}-$hash-"
    }

    @Synchronized fun homeKey(listing: Listing): String? {
        val channel = listing.channel ?: return null
        if (privateMode() || channel.following || listing.query.isNotEmpty() || listing.path.isNotEmpty() ||
            listing.filters.entities.isNotEmpty() || listing.filters.fields.keys.any { it != "flag1" }) return null
        return prefix(listing.site) + "home-" + digest(listOf(channel.field, channel.value,
            listing.filters.fields["flag1"].orEmpty()).joinToString("|")).take(24)
    }

    @Synchronized fun directoryKey(section: String): String? = if (privateMode() ||
        section !in setOf("tag", "category", "channel", "model", "rank")) null else prefix(Site.R34) + "dir-$section"

    private fun shelfKey(key: ShelfKey): String? {
        if (key.shelf == Shelf.HISTORY || key.shelf == Shelf.UPDATES || key.id != null || key.path != null ||
            key.artist != null || key.historyOrder != null) return null
        val user = owner(key.site)?.takeIf { it.isNotBlank() } ?: return null
        if (!key.owner.endsWith(":$user")) return null
        return prefix(key.site) + "shelf-${key.shelf.name}"
    }

    @Synchronized fun shelf(key: ShelfKey, now: Long): ShelfCache.Entry? {
        val head = lookup(shelfKey(key), key.freshnessMs) ?: return null
        return ShelfCache.Entry(head.content, head.number, head.end, now - (clock() - head.saved))
    }

    @Synchronized fun saveShelf(key: ShelfKey, entry: ShelfCache.Entry) {
        val slot = shelfKey(key) ?: return
        if (entry.number > 1 && key.shelf != Shelf.PLAYLISTS) {
            // A merged page cannot seed the next offset. A refresh must discard the old head.
            remove { it == slot }
            return
        }
        save(slot, PageHead(entry.content, number = entry.number, end = entry.end), generation)
    }

    @Synchronized fun invalidate(site: Site, shelf: Shelf?) {
        if (shelf == null) {
            epoch.value++
            owners.remove(site)
        }
        remove { it.startsWith("${site.name}-") && (shelf == null || it.endsWith("-shelf-${shelf.name}")) }
    }

    @Synchronized fun lookup(key: String?, lifetime: Long): PageHead? {
        if (privateMode() || key == null) return null
        return rows[key]?.takeIf { clock() - it.saved in 0L until lifetime }
    }

    @Synchronized fun expiredHome(listing: Listing, slot: String, started: Long): PageHead? {
        if (generation != started || homeKey(listing) != slot) return null
        return rows[slot]?.takeIf {
            it.content.videos.isNotEmpty() && clock() - it.saved in LISTING_LIFETIME until HOME_PREVIEW_LIFETIME
        }
    }

    @Synchronized fun publicCard(site: Site, id: String): Video? {
        if (privateMode()) return null
        val start = prefix(site) + "home-"
        return rows.asSequence().filter { (key, value) -> key.startsWith(start) && clock() - value.saved in 0L until LISTING_LIFETIME }
            .mapNotNull { (_, row) -> row.content.videos.firstOrNull { it.id == id } }.firstOrNull()
    }

    // Called on the startup IO worker. Validate both filenames and decoded content, and
    // discard expired/unknown files rather than exposing partial or malformed pages.
    fun restore() {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (privateMode()) return
        for (file in files) {
            val key = file.name
            val site = Site.entries.firstOrNull { key.startsWith(prefix(it)) }
            val head = runCatching {
                require(site != null && !key.endsWith(".tmp") && rows.size < MAX_HEADS && file.length() in 1L..MAX_SIZE)
                val decoded = decodeHead(site, key, file.readText())
                require(clock() - decoded.saved in 0L until lifetime(key))
                decoded
            }.getOrNull()
            if (head != null) rows[key] = head else file.delete()
        }
    }

    private fun lifetime(key: String) = when {
        "-home-" in key -> HOME_PREVIEW_LIFETIME
        "-dir-" in key -> DIRECTORY_LIFETIME
        else -> ShelfKey(Site.R34, "", Shelf.valueOf(key.substringAfterLast('-'))).freshnessMs
    }

    @Synchronized fun save(key: String?, head: PageHead, started: Long) {
        if (key == null || started != generation || privateMode()) return
        val site = Site.entries.firstOrNull { key.startsWith(prefix(it)) } ?: return
        // A confirmed empty head supersedes an older nonempty result, including filtered
        // first pages. Never turn a filtered empty page into a cached end-of-pagination.
        if (head.content.empty && head.directory.isEmpty() && ("-home-" in key || "-dir-" in key)) {
            remove { it == key }
            return
        }
        val stamped = head.copy(saved = clock())
        // Validate off the UI thread; identity checks keep superseded writes out of the index.
        rows[key] = stamped
        if (rows.size > MAX_HEADS) {
            val expired = rows.minByOrNull { it.value.saved }?.key
            remove { it == expired }
        }
        scope.launch {
            io.withLock {
                if (synchronized(this@PageSnapshotStore) { rows[key] !== stamped }) return@withLock
                val file = File(dir, key)
                val temp = File(dir, "$key.tmp")
                try {
                    val safe = sanitizedHead(site, key, stamped)
                    val bytes = encodeHead(safe).toByteArray()
                    require(bytes.size <= MAX_SIZE)
                    dir.mkdirs()
                    temp.writeBytes(bytes)
                    synchronized(this@PageSnapshotStore) {
                        if (rows[key] === stamped && !privateMode() && key.startsWith(prefix(site))) {
                            if (!temp.renameTo(file)) {
                                file.delete()
                                if (!temp.renameTo(file)) throw IOException("Cannot publish page")
                            }
                            rows[key] = safe
                        } else if (rows[key] === stamped) {
                            rows.remove(key)
                            file.delete()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    synchronized(this@PageSnapshotStore) {
                        if (rows[key] === stamped) rows.remove(key)
                    }
                    file.delete()
                } finally { temp.delete() }
            }
        }
    }

    private fun remove(matches: (String) -> Boolean) {
        val stale = rows.keys.filter(matches)
        if (stale.isEmpty()) return
        stale.forEach(rows::remove)
        scope.launch {
            io.withLock {
                for (key in stale) {
                    if (synchronized(this@PageSnapshotStore) { key !in rows }) File(dir, key).delete()
                }
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        io.withLock {
            synchronized(this@PageSnapshotStore) { epoch.value++; rows.clear(); owners.clear() }
            dir.listFiles()?.forEach { if (it.isFile && !it.delete() && it.exists()) throw IOException("Cannot clear page") }
            Unit
        }
    }

    suspend fun diskBytes(): Long = withContext(Dispatchers.IO) {
        io.withLock { dir.listFiles()?.sumOf { it.length() } ?: 0L }
    }

    private companion object {
        const val MAX_HEADS = 36
        const val MAX_SIZE = 192 * 1024L
    }
}
