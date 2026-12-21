package com.hanestl.flule34.player

import android.content.SharedPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.encodeUtf8

private const val LIMIT = "videoCacheMiB"
private const val RESERVE = 256L * 1024 * 1024
private fun Site.loginKey() = "account_${name}_id"
private fun String.digest() = encodeUtf8().sha256().hex()
private fun Site.partition(owner: String?) = if (owner == null) "$name.guest." else "$name.user.${owner.digest()}."

// A first-party playback endpoint may omit the extension. The response must still
// carry the expected video MIME type, size and a usable version validator.
internal fun cacheablePlaybackUrl(site: Site, url: String): Boolean {
    val target = url.toHttpUrlOrNull() ?: return false
    if (!target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()) return false
    val file = target.encodedPath.trimEnd('/').substringAfterLast('/').lowercase()
    if (file.endsWith(".mp4") || file.endsWith(".webm")) return true
    if (file.isEmpty() || '.' in file || target.port != 443) return false
    val base = site.base.toHttpUrlOrNull()?.host ?: return false
    return target.host == base || target.host.endsWith(".$base")
}

internal fun playbackCacheBytes(option: String?): Long = when (option) {
    "0", "512", "1024", "5120", "10240" -> option.toLong() shl 20
    else -> 2048L shl 20
}

// Changing the limit replays current spans into the new LRU under the SimpleCache monitor.
// Existing readers and pending hole leases remain attached to the same cache instance.
@androidx.annotation.OptIn(UnstableApi::class)
private class AdjustableLru(private var capacity: Long) : CacheEvictor {
    private var delegate = LeastRecentlyUsedCacheEvictor(capacity)
    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() = delegate.onCacheInitialized()
    override fun onSpanAdded(cache: Cache, span: CacheSpan) = delegate.onSpanAdded(cache, span)
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) = delegate.onSpanRemoved(cache, span)
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) =
        delegate.onSpanTouched(cache, oldSpan, newSpan)
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) =
        delegate.onStartFile(cache, key, position, length)

    fun resize(cache: Cache, bytes: Long) = synchronized(cache) {
        if (capacity == bytes) return@synchronized
        capacity = bytes
        delegate = LeastRecentlyUsedCacheEvictor(bytes)
        // Most recent first: when evictions begin, all older spans are evicted on insertion.
        cache.keys.flatMap { cache.getCachedSpans(it) }.sortedByDescending { it.lastTouchTimestamp }
            .forEach { delegate.onSpanAdded(cache, it) }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackCache(
    app: HaruApp, private val prefs: SharedPreferences = app.prefs,
    private val directory: File = File(app.cacheDir, "playback-v1"),
    // Optional playback data should never evict other apps’ caches to claim space.
    private val usable: () -> Long = {
        try { android.os.StatFs(directory.absolutePath).availableBytes } catch (_: IllegalArgumentException) { 0L }
    },
) {
    private val lifecycle = SupervisorJob()
    private val scope = CoroutineScope(lifecycle + Dispatchers.IO)
    private val epochs = Site.entries.associateWith { AtomicLong() }
    internal fun generation(site: Site) = epochs.getValue(site).get()
    private val database = StandaloneDatabaseProvider(app)
    private fun limit() = playbackCacheBytes(prefs.getString(LIMIT, null))
    private val eviction = AdjustableLru(limit())
    private var store: SimpleCache? = null
    private val changes = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        val site = Site.entries.firstOrNull { it.loginKey() == key }
        when {
            site != null -> {
                epochs.getValue(site).incrementAndGet()
                scope.launch { purgeStaleAccounts() }
            }
            key == LIMIT || key == null -> {
                epochs.values.forEach { it.incrementAndGet() }
                scope.launch { synchronizeSettings() }
            }
            key == PRIVATE_MODE -> epochs.values.forEach { it.incrementAndGet() }
        }
    }

    fun start() {
        prefs.registerOnSharedPreferenceChangeListener(changes)
        scope.launch { synchronizeSettings() }
    }

    // Only invoked on playback loading or I/O threads. Failure to acquire an index must
    // leave the normal network pipeline available, even if storage is full or read-only.
    @Synchronized private fun open(): SimpleCache? {
        store?.let { return it }
        return try {
            val cache = SimpleCache(directory, eviction, database)
            try {
                cache.checkInitialization()
                store = cache
                cache
            } catch (failure: Exception) {
                cache.release()
                null
            }
        } catch (_: Exception) { null }
    }

    private fun purgeStaleAccounts() {
        if (!directory.exists()) return
        val cache = open() ?: return
        synchronized(cache) {
            for (site in Site.entries) {
                val allowed = site.partition(prefs.getString(site.loginKey(), null))
                cache.keys.filter { it.startsWith("${site.name}.user.") && !it.startsWith(allowed) }
                    .forEach(cache::removeResource)
            }
        }
    }

    private fun synchronizeSettings() {
        if (!directory.exists()) return
        val cache = open() ?: return
        eviction.resize(cache, limit())
        purgeStaleAccounts()
    }

    suspend fun clearSite(site: Site) = withContext(Dispatchers.IO) {
        epochs.getValue(site).incrementAndGet()
        if (directory.exists()) open()?.let { cache ->
            synchronized(cache) { cache.keys.filter { it.startsWith("${site.name}.") }.forEach(cache::removeResource) }
        }
        Unit
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        epochs.values.forEach { it.incrementAndGet() }
        if (directory.exists()) open()?.let { cache ->
            synchronized(cache) { cache.keys.forEach(cache::removeResource) }
        }
        Unit
    }

    suspend fun diskBytes(): Long = withContext(Dispatchers.IO) {
        if (directory.exists()) open()?.cacheSpace ?: 0L else 0L
    }

    // The factory belongs to a single selection. It cannot be reused after clearing,
    // changing identity, or entering private mode, even if a late network response arrives.
    fun factory(video: Video, stream: Stream, http: DataSource.Factory, head: MediaHead?): DataSource.Factory {
        val site = video.site
        val owner = prefs.getString(site.loginKey(), null)
        val epoch = epochs.getValue(site)
        val initial = epoch.get()
        val allowed = cacheablePlaybackUrl(site, stream.url) && head?.allowDisk != false && video.id.isNotBlank() &&
            !prefs.getBoolean(PRIVATE_MODE, false) && limit() > 0
        fun sameOwner() = owner == prefs.getString(site.loginKey(), null)
        fun validHead() = epoch.get() == initial && sameOwner() && !prefs.getBoolean(PRIVATE_MODE, false)
        if (!allowed) return if (head == null) http else DataSource.Factory {
            HeadDataSource(http.createDataSource(), stream.url, head, ::validHead)
        }
        val prefix = site.partition(owner) + listOf(video.id, stream.quality,
            stream.headers.toSortedMap().entries.joinToString("\u0000") { "${it.key}=${it.value}" })
            .joinToString("\u0000").digest() + "."
        fun active() = validHead() && limit() > 0
        return DataSource.Factory {
            val raw = http.createDataSource()
            val input = if (head == null) raw else HeadDataSource(raw, stream.url, head, ::validHead)
            PlaybackDataSource(input, prefix, stream.url, head,
                { if (active()) open() else null }, ::sameOwner, ::active, { usable() > RESERVE })
        }
    }

    @androidx.annotation.VisibleForTesting
    internal suspend fun release() {
        prefs.unregisterOnSharedPreferenceChangeListener(changes)
        lifecycle.cancelAndJoin()
        store?.release()
        store = null
        database.close()
    }
}
