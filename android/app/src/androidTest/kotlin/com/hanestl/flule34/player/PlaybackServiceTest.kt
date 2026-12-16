package com.hanestl.flule34.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.Detail
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.Site
import com.hanestl.flule34.Stream
import com.hanestl.flule34.Video
import java.io.File
import com.hanestl.flule34.downloads.DownloadTransfer
import com.hanestl.flule34.downloads.restoreVideo
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

internal fun silentWav(file: File) {
    val bytes = 8000 * 2 * 60
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
    file.outputStream().use { it.write(header.array()); it.write(ByteArray(bytes)) }
}

@RunWith(AndroidJUnit4::class)
class PlaybackServiceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HaruApp
    private val expiredRequests = AtomicInteger()

    private suspend fun PlaybackService.awaitState(check: () -> Boolean) {
        withTimeout(10_000) {
            while (!check()) {
                check(!error) { "Media3 playback error: ${player.playerError?.errorCodeName}" }
                delay(40)
            }
        }
    }

    @Test fun playSwitchPauseAndResume() {
        exercisePlayback(null)
        if (InstrumentationRegistry.getArguments().getString("haruLivePlayback") == "true") {
            exercisePlayback(null, online = true)
        }
    }

    @Test fun retryRestoredLegacyDownloadAtSavedPosition() {
        exercisePlayback(null, legacy = true)
    }

    @Test fun pauseDuringManualRetryKeepsRestoredDownloadPaused() {
        exercisePlayback(null, legacy = true, pauseDuringRetry = true)
    }

    @Test fun resumeTransferAndPlayOverLoopback() {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            exercisePlayback(server)
        }
    }

    private suspend fun loopbackItem(server: MockWebServer, file: File, video: Video): Detail {
        val audio = file.readBytes()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("X-Test-Source") != "silence") return MockResponse().setResponseCode(403)
                if (request.path == "/expired.wav") {
                    expiredRequests.incrementAndGet()
                    return MockResponse().setResponseCode(410)
                }
                val range = request.getHeader("Range")
                val offset = range?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                if (offset !in audio.indices) return MockResponse().setResponseCode(416)
                val result = MockResponse().setHeader("Content-Type", "audio/wav")
                    .setHeader("ETag", "\"test-media\"").setHeader("Accept-Ranges", "bytes")
                if (range != null) result.setResponseCode(206)
                    .setHeader("Content-Range", "bytes $offset-${audio.lastIndex}/${audio.size}")
                return result.setBody(Buffer().write(audio, offset, audio.size - offset))
            }
        }
        val url = "http://127.0.0.1:${server.port}/silent.wav"
        val stream = Stream(url, "720p", mapOf("X-Test-Source" to "silence"))
        val part = File.createTempFile("media-", ".part", app.cacheDir)
        val validator = File.createTempFile("media-", ".validator", app.cacheDir)
        try {
            part.writeBytes(audio.copyOf(8192))
            validator.writeText("\"test-media\"")
            DownloadTransfer(app.client, part, validator).run(stream, { _, _ -> }, {})
            val request = requireNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            assertEquals("bytes=8192-", request.getHeader("Range"))
            assertEquals(validator.readText(), request.getHeader("If-Range"))
            assertArrayEquals(audio, part.readBytes())
        } finally {
            part.delete()
            validator.delete()
        }
        return Detail(video, listOf(stream, stream.copy(url = "$url?low", quality = "360p")))
    }

    private suspend fun PlaybackService.checkExpiredSource(server: MockWebServer, playing: Boolean) {
        val before = expiredRequests.get()
        val at = player.currentPosition
        val source = requireNotNull(selected)
        val expired = source.copy(url = "http://127.0.0.1:${server.port}/expired.wav")
        switchTo(expired)
        awaitState {
            expiredRequests.get() > before && !recovering && selected == source &&
                player.playbackState == Player.STATE_READY && player.isPlaying == playing
        }
        assertEquals(playing, player.playWhenReady)
        assertTrue(player.currentPosition in (at - 500)..(at + 2500))
        assertEquals(before + 1, expiredRequests.get())
    }

    private suspend fun PlaybackService.checkHttpsPlayback() {
        withTimeout(30_000) {
            while (player.playbackState != Player.STATE_READY) {
                check(!error) { "HTTPS preparation failed: ${player.playerError?.errorCodeName}" }
                delay(50)
            }
        }
        check(player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
        check(player.isCurrentMediaItemSeekable && player.duration > 2000)
        player.play()
        awaitState { player.isPlaying && player.currentPosition >= 350 }
        player.pause()
        val target = player.duration / 2
        player.seekTo(target)
        awaitState { player.playbackState == Player.STATE_READY && player.currentPosition >= target - 100 }
        assertFalse(player.playWhenReady)
        player.play()
        awaitState { player.isPlaying && player.currentPosition >= target + 300 }
        player.pause()
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
            putString("stream", "HTTPS video: ready, playback, pause, seek and resume passed\n")
        })
    }

    private suspend fun PlaybackService.checkLegacyRetry(token: Any, item: Detail, file: File, pauseDuringRetry: Boolean) {
        awaitState { player.playbackState == Player.STATE_READY }
        player.seekTo(12_000)
        player.play()
        awaitState { player.isPlaying && player.currentPosition >= 12_200 }
        player.pause()
        val paused = player.currentPosition
        detach(token, false)
        val restored = File(file.parentFile, "${file.name} #1 %.wav")
        val stream = Stream(restored.absolutePath, "720p")
        try {
            attach(token, Detail(item.video, listOf(stream)), true)
            withTimeout(15_000) { while (!error) delay(40) }
            assertFalse(recovering)
            assertEquals(stream, selected)
            withContext(Dispatchers.IO) { silentWav(restored) }
            recover(manual = true)
            if (pauseDuringRetry) {
                // Recovery is posted to Main. A pause before preparation must override Retry.
                assertTrue(recovering)
                assertTrue(player.playWhenReady)
                player.pause()
                awaitState { !recovering && player.playbackState == Player.STATE_READY }
                assertFalse(player.playWhenReady)
                assertFalse(player.isPlaying)
            } else awaitState { !recovering && player.isPlaying }
            assertEquals(stream, selected)
            assertTrue(player.currentPosition in (paused - 500)..(paused + 2500))
        } finally {
            detach(token, false)
            restored.delete()
        }
    }

    private fun exercisePlayback(server: MockWebServer?, online: Boolean = false, legacy: Boolean = false,
                                 pauseDuringRetry: Boolean = false) = runBlocking {
        check(app.packageName.endsWith(".nativedebug"))
        withTimeout(10_000) { app.ready.first { it } }
        val file = File.createTempFile("playback-", ".wav", app.cacheDir)
        val id = UUID.randomUUID().toString()
        val video = if (legacy) restoreVideo("hanime1:$id", "Local test", "")
            else Video(Site.R34, id, "Local test", file.toURI().toString())
        val bound = CompletableDeferred<PlaybackService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bound.complete((binder as PlaybackService.LocalBinder).service)
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        val first = Any()
        val second = Any()
        val keys = listOf("autoplay", "background", "rememberPlaybackProgress")
        val saved = app.prefs.all.filterKeys { it in keys }
        var connected = false
        var service: PlaybackService? = null
        try {
            val item = if (online) {
                val url = "https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4"
                Detail(video, listOf(Stream(url, "MP4")))
            } else {
                silentWav(file)
                if (legacy) Detail(video, listOf(Stream(file.toURI().toString(), "720p")))
                else if (server == null) Detail(video, listOf(Stream(file.path, "720p"), Stream(video.url, "360p")))
                else loopbackItem(server, file, video)
            }
            app.prefs.edit().putBoolean("autoplay", false).putBoolean("background", false)
                .putBoolean("rememberPlaybackProgress", !online).apply()
            val intent = Intent(app, PlaybackService::class.java).setAction(PlaybackService.LOCAL_ACTION)
            connected = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            assertTrue(connected)
            val playback = withTimeout(10_000) { bound.await() }
            service = playback
            withContext(Dispatchers.Main) {
                with(playback) {
                    player.volume = 0f
                    attach(first, item, true)
                    if (legacy) {
                        checkLegacyRetry(first, item, file, pauseDuringRetry)
                        return@with
                    }
                    if (online) {
                        checkHttpsPlayback()
                        return@with
                    }
                    awaitState { player.playbackState == Player.STATE_READY }
                    assertFalse(player.playWhenReady)
                    assertTrue(player.duration in 59_000..61_000)
                    player.seekTo(12_000)
                    player.play()
                    awaitState { player.isPlaying && player.currentPosition >= 12_200 }
                    val next = streams.first { it != selected }
                    switchTo(next)
                    awaitState { player.isPlaying && player.currentPosition >= 12_200 }
                    assertEquals(next, selected)
                    if (server != null) {
                        checkExpiredSource(server, playing = true)
                        player.pause()
                        checkExpiredSource(server, playing = false)
                        player.play()
                        awaitState { player.isPlaying }
                    }
                    if (server == null) {
                        val active = player.currentMediaItem
                        val fresh = item.copy(streams = listOf(next.copy(headers = mapOf("X-Test" to "new"))))
                        assertFalse(updateDetail(second, fresh))
                        assertFalse(updateDetail(first, fresh.copy(video = video.copy(site = Site.HANIME))))
                        assertFalse(updateDetail(first, fresh.copy(video = video.copy(id = "other"))))
                        assertEquals(item.streams, streams)
                        assertTrue(updateDetail(first, fresh))
                        assertEquals(fresh.streams, streams)
                        assertEquals(fresh.streams.single(), selectedQuality)
                        switchTo(fresh.streams.single())
                        assertEquals(next, selected)
                        assertSame(active, player.currentMediaItem)
                        assertTrue(player.isPlaying)
                        player.pause()
                        val position = player.currentPosition
                        detach(first, changingConfiguration = true)
                        attach(first, item, true)
                        assertEquals(item.streams, streams)
                        assertSame(active, player.currentMediaItem)
                        assertFalse(player.playWhenReady)
                        assertEquals(position, player.currentPosition)
                        player.play()
                    }
                    visibility(first, false)
                    assertFalse(player.playWhenReady)
                    val paused = player.currentPosition
                    detach(first, false)
                    attach(second, item, true)
                    detach(first, false)
                    awaitState { player.playbackState == Player.STATE_READY }
                    assertEquals(1, player.mediaItemCount)
                    assertEquals(paused.toDouble(), player.currentPosition.toDouble(), 500.0)
                    assertFalse(player.playWhenReady)
                    app.prefs.edit().putBoolean("background", true).apply()
                    player.play()
                    awaitState { player.isPlaying }
                    visibility(second, false)
                    awaitState { player.currentPosition > paused + 300 }
                    assertTrue(player.isPlaying)
                    if (server != null) assertTrue(server.requestCount >= 4)
                    if (server == null) {
                        detach(second, false)
                        val originalLoop = app.prefs.getBoolean("loop", true)
                        attach(first, item, true, queueRepeat = false)
                        awaitState { player.isPlaying }
                        assertTrue(player.currentPosition < 5_000)
                        assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
                        val queue = PlaybackPauseHandle().also { it.current = player }
                        player.seekTo(17_500)
                        player.pause()
                        queue.leaveQueueForCollection()
                        detach(first, false)
                        attach(first, item, true, queueRepeat = false, returning = queue.takeQueueReturn())
                        awaitState { player.playbackState == Player.STATE_READY }
                        assertFalse(player.playWhenReady)
                        assertEquals(17_500.0, player.currentPosition.toDouble(), 500.0)
                        assertTrue(queue.takeQueueReturn() == null)
                        player.play()
                        awaitState { player.isPlaying }
                        queue.leaveQueueForCollection()
                        assertFalse(player.playWhenReady)
                        detach(first, false)
                        attach(first, item, true, queueRepeat = false, returning = queue.takeQueueReturn())
                        awaitState { player.isPlaying }
                        assertTrue(player.currentPosition >= 17_000)
                        player.seekTo(player.duration - 300)
                        awaitState { player.playbackState == Player.STATE_ENDED }
                        val endedItem = player.currentMediaItem
                        queue.replayQueueItem()
                        awaitState { player.isPlaying }
                        assertSame(endedItem, player.currentMediaItem)
                        assertTrue(player.currentPosition < 5_000)
                        detach(first, false)
                        attach(second, item, true, queueRepeat = true)
                        awaitState { player.isPlaying }
                        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
                        detach(second, false)
                        attach(first, item, true)
                        awaitState { player.playbackState == Player.STATE_READY }
                        assertFalse(player.playWhenReady)
                        assertEquals(originalLoop, player.repeatMode == Player.REPEAT_MODE_ONE)
                    }
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                service?.detach(first, false)
                service?.detach(second, false)
                if (connected) app.unbindService(connection)
                val restore = app.prefs.edit()
                keys.forEach { key ->
                    if (key in saved) restore.putBoolean(key, saved[key] as Boolean) else restore.remove(key)
                }
                restore.apply()
            }
            file.delete()
            app.store.removeHistory(video)
        }
    }
}
