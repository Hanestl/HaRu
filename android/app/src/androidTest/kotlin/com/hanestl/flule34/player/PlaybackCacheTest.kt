package com.hanestl.flule34.player

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import com.hanestl.flule34.network.SiteApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.CookieJar
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

private val runner get() = InstrumentationRegistry.getInstrumentation()
private fun report(value: String) = runner.sendStatus(2, Bundle().apply { putString("stream", "PlaybackCache: $value\n") })

@UnstableApi
private class Traffic : TransferListener {
    val count = AtomicLong()
    override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) = Unit
    override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) = Unit
    override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) = Unit
    override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, bytes: Int) {
        if (network) count.addAndGet(bytes.toLong())
    }
}

@UnstableApi
private class Fixture(name: String = UUID.randomUUID().toString()) {
    val app = runner.targetContext.applicationContext as HaruApp
    val id = "playback-fixture-$name"
    val prefs = app.getSharedPreferences(id, Context.MODE_PRIVATE)
    val dir = File(app.cacheDir, id)
    val data = runner.context.assets.open("haru-colors.mp4").use { it.readBytes() }
    var room = Long.MAX_VALUE
    var cache = PlaybackCache(app, prefs, dir) { room }
    val bytes = AtomicLong()
    val movie = Video(Site.R34, "a", "fixture", "")
    val stream = Stream("https://example.invalid/movie.mp4?sig=sample", "720p")
    var tag = "\"v1\""
    var denied = false
    var incompleteHead = false
    var noStore = false
    var checks = 0
    private val network = DataSource.Factory {
        object : DataSource {
            private var position = 0
            private var end = 0
            private var begin = 0
            private var probe = false
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun getUri(): Uri = Uri.parse("https://example.invalid/movie.mp4?sig=redirection")
            override fun getResponseHeaders() = buildMap {
                put("content-type", listOf("video/mp4"))
                if (!probe || !incompleteHead) put("ETag", listOf(tag))
                put("Content-Length", listOf((end - begin).toString()))
                if (noStore) put("Cache-Control", listOf("private, no-store"))
                if (begin > 0 || end < data.size) put("Content-Range", listOf("bytes $begin-${end - 1}/${data.size}"))
            }
            override fun open(dataSpec: DataSpec): Long {
                if (denied) throw IOException("No access")
                probe = dataSpec.httpMethod == DataSpec.HTTP_METHOD_HEAD
                if (probe) checks++
                begin = dataSpec.position.toInt()
                position = begin
                end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) data.size
                    else minOf(data.size, begin + dataSpec.length.toInt())
                return (end - position).toLong()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (end == position) return C.RESULT_END_OF_INPUT
                val count = minOf(end - position, length)
                data.copyInto(buffer, offset, position, position + count)
                position += count
                bytes.addAndGet(count.toLong())
                return count
            }
            override fun close() = Unit
        }
    }

    fun source(video: Video = movie, media: Stream = stream, head: MediaHead? = null) =
        cache.factory(video, media, network, head)
    fun consume(video: Video = movie, media: Stream = stream, count: Int = data.size, head: MediaHead? = null): Long {
        val before = bytes.get()
        val actual = readBytes(source(video, media, head), media, count)
        assertArrayEquals(data.copyOf(count), actual)
        return bytes.get() - before
    }
    suspend fun cleanup() {
        cache.clear()
        cache.release()
        app.deleteSharedPreferences(id)
        check(dir.parentFile == app.cacheDir && dir.name.startsWith("playback-fixture-"))
        dir.deleteRecursively()
    }
}

@UnstableApi
private fun readBytes(factory: DataSource.Factory, stream: Stream, count: Int): ByteArray {
    val input = factory.createDataSource()
    val out = ByteArrayOutputStream()
    return try {
        input.open(DataSpec(Uri.parse(stream.url)).withAdditionalHeaders(mapOf("Icy-MetaData" to "1")))
        val buffer = ByteArray(32768)
        while (out.size() < count) {
            val n = input.read(buffer, 0, minOf(count - out.size(), buffer.size))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    } finally { input.close() }
}

@UnstableApi
class PlaybackCacheTest {
    private fun fixture(block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture()
        try { fixture.block() } finally { fixture.cleanup() }
    }

    @Test fun reentrySwitchAndReopenReuseProgressiveMedia() = fixture {
        val first = consume()
        assertEquals(data.size.toLong(), first)
        assertEquals(0L, consume())
        assertEquals(first, consume(movie.copy(id = "b")))
        assertEquals(0L, consume())
        assertEquals(first, consume(media = stream.copy(quality = "1080p")))
        assertEquals(first, consume(movie.copy(site = Site.HANIME)))
        assertEquals(0L, consume(media = stream.copy(url = stream.url + "2")))
        incompleteHead = true
        assertEquals(0L, consume())
        incompleteHead = false
        cache.release()
        cache = PlaybackCache(app, prefs, dir)
        val reopen = consume()
        assertEquals(0L, reopen)
        check(checks >= 4)
        report("first=$first replay=0 switchBack=0 reopen=$reopen")
    }

    @Test fun remainingBytesOnlyAndAnonymousHeadFeedsReplay() = fixture {
        val first = consume(count = 256)
        val second = consume()
        assertEquals(256L, first)
        assertEquals(data.size - first, second)
        assertEquals(0L, consume())
        cache.clear()
        val head = MediaHead(data.copyOf(128), data.size.toLong(), "ETag" to tag)
        assertEquals(data.size - 128L, consume(head = head))
        assertEquals(0L, consume())
        report("partial=$first remaining=$second head=128 subsequent=0")
    }

    @Test fun validatorPermissionAndAccountChangesNeverUseOldMedia() = fixture {
        val all = consume()
        tag = "\"v2\""
        assertEquals(all, consume())
        denied = true
        try { consume(); fail("Access required") } catch (_: IOException) { }
        denied = false
        prefs.edit().putString("account_R34_id", "fixture-alice").commit()
        assertEquals(all, consume())
        val reader = source().createDataSource()
        try {
            reader.open(DataSpec(Uri.parse(stream.url)))
            prefs.edit().putString("account_R34_id", "fixture-bob").commit()
            try { reader.read(ByteArray(8), 0, 8); fail() } catch (_: IOException) { }
        } finally { reader.close() }
        assertEquals(all, consume())
        cache.clearSite(Site.R34)
        assertEquals(0L, cache.diskBytes())
    }

    @Test fun clearDuringWriteAndPrivateOrLowStorageBypass() = fixture {
        val reader = source().createDataSource()
        try {
            reader.open(DataSpec(Uri.parse(stream.url)))
            reader.read(ByteArray(100), 0, 100)
            cache.clear()
        } finally { reader.close() }
        val all = data.size.toLong()
        assertEquals(0L, cache.diskBytes())
        room = 0
        assertEquals(all, consume())
        assertEquals(0L, cache.diskBytes())
        room = Long.MAX_VALUE
        noStore = true
        assertEquals(all, consume())
        assertEquals(0L, cache.diskBytes())
        noStore = false
        val excluded = MediaHead(data.copyOf(128), data.size.toLong(), "ETag" to tag, allowDisk = false)
        assertEquals(all - 128, consume(head = excluded))
        assertEquals(0L, cache.diskBytes())
        assertEquals(all, consume())
        prefs.edit().putBoolean(PRIVATE_MODE, true).commit()
        assertEquals(all, consume())
        assertEquals(all, consume(movie.copy(id = "private")))
        assertEquals(all, cache.diskBytes())
        prefs.edit().putBoolean(PRIVATE_MODE, false).putString("videoCacheMiB", "0").commit()
        assertEquals(all, consume())
    }

    @Test fun privateModeDuringReadFallsBackAndZeroCapacityPurges() = fixture {
        val total = consume()
        cache.start()
        val reader = source().createDataSource()
        try {
            reader.open(DataSpec(Uri.parse(stream.url)))
            assertEquals(96, reader.read(ByteArray(96), 0, 96))
            assertEquals(total, bytes.get())
            prefs.edit().putBoolean(PRIVATE_MODE, true).commit()
            val next = ByteArray(48)
            assertEquals(48, reader.read(next, 0, 48))
            assertArrayEquals(data.copyOfRange(96, 144), next)
            assertEquals(total + 48, bytes.get())
        } finally { reader.close() }
        prefs.edit().putString("videoCacheMiB", "0").commit()
        withTimeout(5_000) { while (cache.diskBytes() != 0L) delay(20) }
    }

    @Test fun actualDecoderReplaysAfterSwitch() = fixture {
        withContext(Dispatchers.Main) {
            val player = ExoPlayer.Builder(app).build()
            val surfaceTexture = android.graphics.SurfaceTexture(false)
            val surface = android.view.Surface(surfaceTexture)
            try {
                player.volume = 0f
                player.setVideoSurface(surface)
                var frames = 0
                player.addListener(object : Player.Listener { override fun onRenderedFirstFrame() { frames++ } })
                suspend fun start(video: Video): Long {
                    val before = bytes.get()
                    val prior = frames
                    player.setMediaSource(DefaultMediaSourceFactory(source(video)).createMediaSource(MediaItem.fromUri(stream.url)))
                    player.prepare()
                    player.play()
                    withTimeout(15_000) {
                        while (frames == prior || player.currentPosition < 150L || player.bufferedPosition < player.duration - 100L) {
                            player.playerError?.let { throw AssertionError("Clip playback failed: ${it.errorCodeName}", it) }
                            delay(40)
                        }
                    }
                    return bytes.get() - before
                }
                val first = start(movie)
                val other = start(movie.copy(id = "b"))
                val back = start(movie)
                check(first > 0 && other > 0 && back == 0L)
                report("decoded first=$first B=$other back=$back")
            } finally {
                player.release()
                surface.release()
                surfaceTexture.release()
            }
        }
    }
}

@UnstableApi
class PlaybackCacheExperiment {
    @Test fun crossProcess() = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("haruVideoCache")
        assumeTrue(phase == "seed" || phase == "verify")
        val fixture = Fixture("cross-process")
        check(fixture.app.packageName.endsWith(".regression.nativedebug"))
        if (phase == "seed") {
            fixture.cache.clear()
            val first = fixture.consume()
            assertEquals(fixture.data.size.toLong(), first)
            fixture.cache.release()
            report("seed bytes=$first")
        } else try {
            assertEquals(0L, fixture.consume())
            check(fixture.checks > 0)
            report("verify bytes=0")
        } finally { fixture.cleanup() }
    }

    @Test fun publicMedia() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("haruVideoCache") == "live")
        val fixture = Fixture()
        check(fixture.app.packageName.endsWith(".regression.nativedebug"))
        val client = publicPreloadClient()
        check(client.cookieJar === CookieJar.NO_COOKIES)
        val api = SiteApi(client.newBuilder().followRedirects(false).build())
        val results = mutableListOf<String>()
        try {
            for (site in Site.entries) {
                var stage = "feed"
                try {
                    val video = api.feed(site).first()
                    stage = "detail"
                    val detail = api.detail(video)
                    val stream = checkNotNull(chooseStream(detail.streams, "1080p"))
                    val traffic = Traffic()
                    val prohibited = AtomicLong()
                    val path = Uri.parse(stream.url).path.orEmpty().trimEnd('/').lowercase()
                    report("${site.name} suffix=${path.endsWith(".mp4") || path.endsWith(".webm")}")
                    val traced = client.newBuilder().addInterceptor { chain ->
                        val response = chain.proceed(chain.request())
                        val etag = response.header("ETag")
                        val modified = response.header("Last-Modified")
                        val headers = response.headers.toMultimap()
                        val mime = response.header("Content-Type")?.substringBefore(';')?.lowercase()
                        val progressive = mime in setOf("video/mp4", "video/webm", "application/octet-stream")
                        if (chain.request().method == "GET" && response.isSuccessful && progressive &&
                            response.cacheControl.noStore) prohibited.incrementAndGet()
                        report("${site.name} ${chain.request().method} status=${response.code} " +
                            "range=${response.header("Content-Range") != null} " +
                            "len=${response.header("Content-Length")?.toLongOrNull() != null} " +
                            "strong=${etag != null && strongTag.matches(etag)} " +
                            "modified=${modified != null && modifiedDate.matches(modified)} " +
                            "noStore=${response.cacheControl.noStore} mime=$progressive " +
                            "validated=${mediaVersion(stream.url, headers, 0) != null}")
                        response
                    }.build()
                    val http = OkHttpDataSource.Factory(traced).setDefaultRequestProperties(stream.headers)
                    val network = DataSource.Factory { http.createDataSource().also { it.addTransferListener(traffic) } }
                    fun read() = readBytes(fixture.cache.factory(video, stream, network, null), stream, 1024 * 1024)
                    stage = "first"
                    val initial = fixture.cache.diskBytes()
                    val first = read()
                    val stored = fixture.cache.diskBytes() - initial
                    val firstProhibited = prohibited.getAndSet(0) > 0
                    report("${site.name} cachedBytes=$stored")
                    val firstBytes = traffic.count.getAndSet(0)
                    stage = "second"
                    val second = read()
                    val secondBytes = traffic.count.get()
                    val same = first.contentEquals(second)
                    report("${site.name} first=$firstBytes second=$secondBytes same=$same")
                    check(firstBytes > 0L && firstBytes == first.size.toLong() && same)
                    val finalBytes = fixture.cache.diskBytes() - initial
                    if (firstProhibited) {
                        check(prohibited.get() > 0 && secondBytes == firstBytes && stored == 0L && finalBytes == 0L)
                        report("${site.name} policy=NO_STORE onlineTwice=true persisted=0")
                    } else {
                        check(prohibited.get() == 0L && stored == firstBytes && finalBytes == stored && secondBytes == 0L)
                        report("${site.name} policy=CACHE_HIT secondBody=0")
                    }
                    results += site.name
                } catch (e: Exception) {
                    report("${site.name} $stage ${e.javaClass.simpleName}")
                }
            }
            check(results.size == Site.entries.size)
        } finally {
            fixture.cleanup()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
