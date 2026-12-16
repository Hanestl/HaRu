package com.hanestl.flule34.player

import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Site
import com.hanestl.flule34.network.SiteApi
import com.hanestl.flule34.network.USER_AGENT
import com.hanestl.flule34.network.feedUrl
import com.hanestl.flule34.network.withSiteHeaders
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test

@UnstableApi
class SiteDecodeTest {
    @Test fun ruleVideo() = decode(Site.R34)
    @Test fun hanimeVideo() = decode(Site.HANIME)

    private fun platformResult(url: java.net.URL): String {
        if (java.net.CookieHandler.getDefault() != null) return "skipped: CookieHandler configured"
        return try {
            val connection = url.openConnection() as javax.net.ssl.HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                "HTTP ${connection.responseCode}"
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            e.javaClass.simpleName
        }
    }

    private fun decode(site: Site) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("haruSiteDecode") == "true")
        assumeTrue(Build.VERSION.SDK_INT >= 26)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName in setOf("com.hanestl.flule34.nativedebug", "com.hanestl.flule34.regression.nativedebug"))
        val client = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
            .withSiteHeaders()
            .followRedirects(false).connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()
        var stage = "feed"
        try {
            val api = SiteApi(client)
            val card = runBlocking { api.feed(site).first() }
            stage = "detail"
            val detail = runBlocking { api.detail(card) }
            check(detail.video.site == site && detail.video.id == card.id)
            val stream = requireNotNull(chooseStream(detail.streams, preferredQuality("1080p", "automatic", false)))
            val url = requireNotNull(stream.url.toHttpUrlOrNull())
            check(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
            val media = client.newBuilder().followRedirects(true).followSslRedirects(false)
                .addNetworkInterceptor { chain ->
                    val target = chain.request().url
                    if (!target.isHttps || target.username.isNotEmpty() || target.password.isNotEmpty()) {
                        throw IOException("Invalid redirect")
                    }
                    chain.proceed(chain.request())
                }.build()
            val headers = stream.headers.filterKeys { it.lowercase() in setOf("referer", "origin", "user-agent") }
            val http = OkHttpDataSource.Factory(media).setDefaultRequestProperties(headers)
            stage = "decode"
            runBlocking(Dispatchers.Main) {
                val texture = SurfaceTexture(false)
                val surface = Surface(texture)
                val player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(http)).build()
                try {
                    var firstFrame = false
                    player.volume = 0f
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
                    player.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() { firstFrame = true }
                    })
                    player.setVideoSurface(surface)
                    player.setMediaItem(MediaItem.fromUri(stream.url))
                    player.prepare()
                    player.play()
                    withTimeout(25_000) {
                        while (!firstFrame || !player.isPlaying || player.currentPosition < 150) {
                            player.playerError?.let { error(it.errorCodeName) }
                            delay(25)
                        }
                    }
                    check(player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
                    check(!player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                    player.pause()
                    check(!player.playWhenReady)
                } finally {
                    player.release()
                    surface.release()
                    texture.release()
                }
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "${site.name}: offscreen frame, progress and pause passed\n")
            })
        } catch (e: Exception) {
            // Keep exception messages and signed URLs out of instrumentation output.
            val types = generateSequence<Throwable>(e) { it.cause }.take(6)
                .joinToString(" -> ") { it.javaClass.simpleName }
            val reason = if (e is javax.net.ssl.SSLHandshakeException) {
                val message = e.message.orEmpty().lowercase()
                when {
                    "certificate" in message || "trust anchor" in message -> "certificate validation"
                    "closed" in message || "reset" in message || "eof" in message -> "connection interrupted"
                    "alert" in message -> "TLS alert"
                    else -> "unclassified handshake"
                }
            } else "request failed"
            val compare = site == Site.HANIME && stage == "feed" && e is javax.net.ssl.SSLHandshakeException &&
                InstrumentationRegistry.getArguments().getString("haruCompareHttps") == "true"
            val diagnostic = if (compare) {
                val url = feedUrl(site, "", 1, emptyMap()).toUrl()
                "; Android HTTPS: ${platformResult(url)}"
            } else ""
            throw AssertionError("${site.name} $stage: $types ($reason)$diagnostic")
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
