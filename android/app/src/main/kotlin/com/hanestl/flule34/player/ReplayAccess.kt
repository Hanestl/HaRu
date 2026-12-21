package com.hanestl.flule34.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.IOException
import java.io.InterruptedIOException
import okhttp3.Call

internal class ResumeRejected : IOException("Media response no longer matches the buffered item")

// Only the already-authorized progressive stream may keep its decoder for a short UI round trip.
// A cold open still goes through the normal HTTP + cache validator. Never extends that window.
@androidx.annotation.OptIn(UnstableApi::class)
internal class ReplayAccess(private val url: String, private val now: () -> Long) {
    @Volatile private var denied = false
    @Volatile private var deadline = 0L
    private var version: MediaVersion? = null
    private val gate = ReplayGate()
    val parked get() = gate.parked
    fun park() = gate.park()
    fun resume() = gate.resume()
    fun discard() {
        denied = true
        gate.discard()
    }

    fun authorized() = !denied && now() < deadline

    @Synchronized
    internal fun opened(specUrl: String, headers: Map<String, List<String>>, position: Long, started: Long,
                        probe: Boolean = false) {
        val media = mediaVersion(url, headers, position)
        // A missing validator on an initial HEAD is inconclusive. Only a validated GET can
        // grant access after such a probe. Respect explicit origin restrictions on either.
        if (probe && version == null && media == null && specUrl == url &&
            headers.keys.none { it.equals("Cache-Control", true) }) return
        if (specUrl != url || media == null || (version != null && !media.matches(version))) {
            denied = true
            return
        }
        version = media
        var remaining = 30L
        val age = headers.entries.firstOrNull { it.key.equals("Age", true) }
            ?.value?.singleOrNull()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        for ((name, values) in headers) {
            if (!name.equals("Cache-Control", true)) continue
            for (directive in values.flatMap { it.split(',') }) {
                when (directive.substringBefore('=').trim().lowercase()) {
                    "no-cache", "no-store" -> denied = true
                    "max-age" -> {
                        val seconds = directive.substringAfter('=').trim().trim('"').toLongOrNull() ?: 0L
                        remaining = minOf(remaining, seconds.coerceAtLeast(0L) - age)
                    }
                }
            }
        }
        if (remaining <= 0L) denied = true else deadline = started + remaining * 1000L
    }

    // OkHttp cancellation terminates the response immediately, including a blocked read.
    // Keep the Media3 loader and the cache writer at the last byte actually delivered.
    fun monitor(client: Call.Factory, headers: Map<String, String>) = DataSource.Factory {
        var ticket = -1L
        var call: Call? = null
        val factory = Call.Factory { request ->
            client.newCall(request).also { created ->
                call = created
                if (!gate.register(ticket, created)) created.cancel()
            }
        }
        val source = OkHttpDataSource.Factory(factory).setDefaultRequestProperties(headers).createDataSource()
        object : DataSource by source {
            override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders

            private lateinit var spec: DataSpec
            private var delivered = 0L
            private var size = -1L

            override fun close() {
                call?.let(gate::unregister)
                call = null
                source.close()
            }

            override fun open(dataSpec: DataSpec): Long {
                spec = dataSpec
                delivered = 0
                size = -1
                return connect()
            }

            private fun connect(): Long {
                val part = spec.subrange(delivered)
                while (true) {
                    ticket = gate.awaitActive()
                    val started = now()
                    val count = try {
                        source.open(part)
                    } catch (failure: IOException) {
                        close()
                        if (gate.interrupted(ticket)) continue
                        if (part.httpMethod != DataSpec.HTTP_METHOD_HEAD) denied = true
                        throw failure
                    }
                    val continuation = size >= 0 || delivered > 0
                    if (continuation && part.position > 0 && (source.responseCode != 206 ||
                            source.responseHeaders.keys.none { it.equals("Content-Range", true) })) {
                        denied = true
                        close()
                        throw ResumeRejected()
                    }
                    opened(part.uri.toString(), source.responseHeaders, part.position, started,
                        probe = part.httpMethod == DataSpec.HTTP_METHOD_HEAD)
                    if (continuation && !authorized()) {
                        close()
                        throw ResumeRejected()
                    }
                    if (size < 0) size = count
                    return count
                }
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (size >= 0 && delivered == size) return androidx.media3.common.C.RESULT_END_OF_INPUT
                while (true) {
                    if (gate.interrupted(ticket)) {
                        close()
                        connect()
                    }
                    val count = try {
                        source.read(buffer, offset, length)
                    } catch (failure: IOException) {
                        if (gate.interrupted(ticket)) continue
                        throw failure
                    }
                    if (count < 0 && gate.interrupted(ticket)) continue
                    if (count > 0) delivered += count
                    return count
                }
            }
        }
    }
}

// Only loader threads wait. Closing the player wakes them before ExoPlayer.stop/release.
internal class ReplayGate {
    private val lock = Object()
    private val calls = mutableSetOf<Call>()
    @Volatile private var generation = 0L
    @Volatile var parked = false
        private set
    private var closed = false

    fun interrupted(ticket: Long) = ticket != generation

    fun register(ticket: Long, call: Call) = synchronized(lock) {
        !closed && !parked && !interrupted(ticket) && calls.add(call)
    }

    fun unregister(call: Call) = synchronized(lock) { calls.remove(call) }

    fun awaitActive(): Long = synchronized(lock) {
        try {
            while (parked && !closed) lock.wait()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Media loader interrupted")
        }
        if (closed) throw InterruptedIOException("Media source released")
        generation
    }

    fun park() = interrupt(false)
    fun discard() = interrupt(true)

    private fun interrupt(permanent: Boolean) {
        val pending = synchronized(lock) {
            if (closed) return
            parked = true
            closed = permanent
            generation++
            if (closed) lock.notifyAll()
            calls.toList().also { calls.clear() }
        }
        pending.forEach { it.cancel() }
    }

    fun resume() = synchronized(lock) {
        if (!closed) {
            parked = false
            lock.notifyAll()
        }
    }
}
