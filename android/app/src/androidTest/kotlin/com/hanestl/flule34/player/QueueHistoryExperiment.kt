package com.hanestl.flule34.player

import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.*
import com.hanestl.flule34.account.*
import com.hanestl.flule34.network.*
import com.hanestl.flule34.storage.storageId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assume.assumeTrue
import org.junit.Test

// Explicit consent only: B, C and playback controls may change the live account history.
// No account data, item IDs, response bodies or URLs are sent to the instrumentation host.
@UnstableApi
class QueueHistoryExperiment {
    @Test fun rule() = evaluate(Site.R34)
    @Test fun hanime() = evaluate(Site.HANIME)

    private fun evaluate(site: Site) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("haruHistoryExperiment") == "consented")
        val runner = InstrumentationRegistry.getInstrumentation()
        val app = runner.targetContext.applicationContext as HaruApp
        check(app.packageName == "com.hanestl.flule34.regression.nativedebug")
        val account = AccountApi(app, site)
        val publicClient = OkHttpClient.Builder().withSiteHeaders().cookieJar(CookieJar.NO_COOKIES)
            .followSslRedirects(false).callTimeout(20, TimeUnit.SECONDS).addNetworkInterceptor { chain ->
                val request = chain.request()
                check(request.url.isHttps && request.header("Cookie") == null && request.header("Authorization") == null)
                chain.proceed(request)
            }.build()
        val guest = SiteApi(publicClient)
        fun report(message: String) = runner.sendStatus(2, Bundle().apply {
            putString("stream", "HISTORY ${site.name} $message\n")
        })
        var stage = "ready"
        try { runBlocking(Dispatchers.IO) {
            withTimeout(10_000) { app.ready.first { it } }
            stage = "account-history"
            val production = args.getString("checkPublicPreload") == "true"
            suspend fun recent(): List<String> {
                val first = account.page(Shelf.HISTORY, 1).videos.map { it.id }
                if (!production || site != Site.R34) return first
                val more = account.page(Shelf.HISTORY, 2).videos.map { it.id }
                return (first + more).distinct()
            }
            val baseline = recent()
            report("baseline=${baseline.size}")
            stage = "list"
            val candidates = app.api.feed(site).distinctBy { it.id }.filterNot { it.id in baseline }
            check(candidates.size >= 10)
            val rows = "ABCDEFGHIJ".toList().zip(candidates.shuffled()).toMap()
            fun row(key: Char) = rows.getValue(key)
            suspend fun snapshot(label: String) {
                stage = "history-$label"
                val ids = recent()
                val hits = rows.filterValues { it.id in ids }.keys.joinToString("").ifEmpty { "none" }
                report("$label size=${ids.size} changed=${ids != baseline} hits=$hits")
            }
            suspend fun detail(key: Char, anon: Boolean): Stream {
                stage = "$key-detail"
                val item = row(key)
                val d = if (anon) guest.refreshDetail(item) else app.api.refreshDetail(item)
                check(d.video.id == item.id && d.video.site == site)
                val stream = requireNotNull(chooseStream(d.streams, preferredQuality("1080p", "automatic", false)))
                val u = stream.url.toHttpUrl()
                check(u.isHttps && u.username.isEmpty() && u.password.isEmpty())
                return stream
            }
            suspend fun head(key: Char, stream: Stream, anon: Boolean): MediaHead? {
                stage = "$key-head"
                val client = if (anon) publicClient else app.client
                val bytes = readMediaHead(client, stream, headLimit(false))
                report("$key headBytes=${bytes?.bytes?.size ?: 0}")
                return bytes
            }
            if (production) {
                val preloader = PublicPreload()
                val owner = app.prefs.getString("account_${site.name}_id", null)
                check(owner != null)
                val quality = preferredQuality("1080p", "automatic", false)
                suspend fun prepare(key: Char): NextHead? {
                    stage = "$key-prepare"
                    val target = row(key)
                    val previous = app.api.cachedDetail(target)
                    val head = preloader.warm(target, quality, false, owner)
                    report("$key prefix=${head != null}")
                    check(app.api.cachedDetail(target) === previous)
                    return head
                }
                // Exercise an abandoned entry and a genuinely changed next item.
                val list = LocalQueue(listOf(row('A'), row('G'), row('H'), row('I')))
                suspend fun optional(key: Char): NextHead? = try { prepare(key) }
                    catch (e: java.io.IOException) {
                        currentCoroutineContext().ensureActive()
                        report("$key skipped=${e.javaClass.simpleName}")
                        null
                    }
                optional('G')
                val order = QueueTraversal()
                val old = requireNotNull(order.preload(list.videos, 0, QueueMode.RANDOM, true, emptySet()))
                val k = rows.entries.first { it.value == old }.key
                if (k != 'G') optional(k)
                order.reset()
                // The abandoned candidate no longer participates in the next prediction.
                val other = order.preload(list.videos, 0, QueueMode.RANDOM, true,
                    setOf(old.storageId))
                check(other != null && other != old)
                snapshot("exit-and-shuffle")
                var incomplete = 0
                suspend fun open(key: Char, warm: NextHead?, tag: String) {
                    val start = SystemClock.elapsedRealtime()
                    val actual = detail(key, false)
                    val media = warm?.match(row(key), owner, actual)
                    report("$tag detailsMs=${SystemClock.elapsedRealtime()-start} hit=${media != null}")
                    stage = "$tag-play"
                    try {
                        play(app, actual, media, start) { report("$tag firstFrameMs=$it") }
                        report("$tag progressed=true")
                    } catch (e: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        incomplete++
                        report("$tag timeout=true")
                    }
                }
                if (args.getString("historyOnly") == "true") {
                    detail('C', false)
                    snapshot("detail-only")
                    val warm = optional('F')
                    snapshot("public-warm")
                    open('F', warm, "F-control")
                } else {
                    // Two different videos; alternate the order of cold and warm opens.
                    for (key in "BF") {
                        if (key == 'B') open(key, null, "B-cold")
                        val warm = optional(key)
                        snapshot("before-$key-warm")
                        if (warm != null) open(key, warm, "$key-warm")
                        if (key == 'F') {
                            snapshot("after-F-warm")
                            open(key, null, "F-cold")
                        }
                    }
                }
                snapshot("opened")
                delay(60_000)
                snapshot("after-60s")
                if (incomplete != 0) throw AssertionError("HISTORY ${site.name} playbackTimeouts=$incomplete")
                return@runBlocking
            }
            // A: list + ordinary image. J: list only. Neither is opened.
            val thumb = row('A').thumbnail.toHttpUrl()
            check(thumb.isHttps)
            app.client.newCall(Request.Builder().url(thumb).build()).execute().use { report("A image=${it.code}") }
            snapshot("listed")
            // B: signed-in details only. C: observe separately before and after requesting the prefix.
            detail('B', false)
            val c = detail('C', false)
            snapshot("signed-details")
            head('C', c, false)
            snapshot("signed-media")
            // D/E: anonymous detail / detail + prefix. F: anonymous warmup, then a real open.
            detail('D', true)
            val e = detail('E', true)
            val f = detail('F', true)
            // I: public detail, followed only by an ordinary player media request.
            val i = detail('I', true)
            snapshot("public-details")
            head('E', e, true)
            val prefix = head('F', f, true)
            head('I', i, false)
            snapshot("media-only")
            delay(4000)
            snapshot("before-open")
            val start = SystemClock.elapsedRealtime()
            val current = detail('F', false)
            val reused = prefix?.takeIf { current == f }
            report("F exactStream=${current == f} reuse=${reused != null}")
            stage = "F-play"
            play(app, current, reused, start) { report("F firstFrameMs=$it") }
            snapshot("after-play")
            // G/H: abandon a computed next item on exit / after changing order. No signed open.
            for (key in "GH") {
                val queue = LocalQueue(listOf(row('F'), row(key), row('J')))
                val order = QueueTraversal()
                val next = order.preload(queue.videos, 0, QueueMode.ALL, true, emptySet())
                check(next == row(key))
                head(key, detail(key, true), true)
                if (key == 'H') check(order.preload(queue.videos, 0, QueueMode.STOP, true, emptySet()) == null)
            }
            snapshot("abandoned")
            delay(15000)
            snapshot("delayed")
        } } catch (e: Exception) {
            val reason = if (e is HttpFailure) "HTTP${e.status}" else e.javaClass.simpleName
            throw AssertionError("HISTORY ${site.name} stopped=$stage type=$reason")
        } finally {
            publicClient.connectionPool.evictAll()
            publicClient.dispatcher.executorService.shutdown()
        }
    }

    private suspend fun play(app: HaruApp, stream: Stream, prefix: MediaHead?, start: Long,
                             frame: (Long) -> Unit) = withContext(Dispatchers.Main) {
        val http = OkHttpDataSource.Factory(app.client).setDefaultRequestProperties(stream.headers)
        val factory = if (prefix == null) http else DataSource.Factory {
            HeadDataSource(http.createDataSource(), stream.url, prefix)
        }
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        val player = ExoPlayer.Builder(app).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
        try {
            var rendered = false
            player.volume = 0f
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            player.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!rendered) frame(SystemClock.elapsedRealtime() - start)
                    rendered = true
                }
            })
            player.setVideoSurface(surface)
            player.setMediaItem(MediaItem.fromUri(stream.url))
            player.prepare()
            player.play()
            withTimeout(30_000) {
                while (!rendered || player.currentPosition < 3500) {
                    check(player.playerError == null)
                    if (player.playbackState == Player.STATE_ENDED) {
                        check(rendered && player.currentPosition > 0 && player.currentPosition >= player.duration - 100)
                        break
                    }
                    delay(25)
                }
            }
        } finally { player.release(); surface.release(); texture.release() }
    }
}
