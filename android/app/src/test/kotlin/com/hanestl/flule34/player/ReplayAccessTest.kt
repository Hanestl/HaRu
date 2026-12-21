package com.hanestl.flule34.player

import org.junit.Assert.*
import org.junit.Test

class ReplayAccessTest {
    private val url = "https://example.invalid/short.mp4?version=1"
    private val headers = mapOf("Content-Type" to listOf("video/mp4"), "Content-Length" to listOf("500"),
        "ETag" to listOf("\"v1\""))
    private var stamp = 100L
    private val access = ReplayAccess(url) { stamp }

    @Test fun onlyAnAuthorizedOpenStartsATimeBoundWindow() {
        assertFalse(access.authorized())
        access.opened(url, headers, 0L, stamp)
        assertTrue(access.authorized())
        stamp += 29_999L
        assertTrue(access.authorized())
        stamp++
        assertFalse(access.authorized())
    }

    @Test fun invalidationIsStickyAcrossFurtherReads() {
        for (refused in listOf(headers - "ETag", headers + ("ETag" to listOf("\"v2\"")),
            headers + ("Cache-Control" to listOf("private", "NO-STORE")),
            headers + ("Cache-Control" to listOf("No-Cache")),
            headers + ("cache-control" to listOf("private, MAX-AGE = 0")))) {
            val test = ReplayAccess(url) { stamp }
            test.opened(url, headers, 0L, stamp)
            test.opened(url, refused, 0L, stamp)
            test.opened(url, headers, 0L, stamp)
            assertFalse(test.authorized())
        }
    }

    @Test fun honorsShorterOriginDeadlineAndAge() {
        access.opened(url, headers + mapOf("Cache-Control" to listOf("private, max-age=3"),
            "Age" to listOf("2")), 0L, stamp)
        stamp += 999L
        assertTrue(access.authorized())
        stamp++
        assertFalse(access.authorized())
    }

    @Test fun cancelledCallsCannotLeakIntoAResumedSelection() {
        val requests = okhttp3.OkHttpClient()
        fun call() = requests.newCall(okhttp3.Request.Builder().url(url).build())
        val gate = ReplayGate()
        val first = call()
        val finished = call()
        val initial = gate.awaitActive()
        assertTrue(gate.register(initial, first))
        assertTrue(gate.register(initial, finished))
        gate.unregister(finished)
        gate.park()
        assertTrue(first.isCanceled())
        assertFalse(finished.isCanceled())
        assertTrue(gate.interrupted(initial))
        assertFalse(gate.register(initial, call()))
        gate.resume()
        assertFalse(gate.register(initial, call()))
        val newCall = call()
        assertTrue(gate.register(gate.awaitActive(), newCall))
        gate.discard()
        assertTrue(newCall.isCanceled())
        gate.resume()
        assertThrows(java.io.InterruptedIOException::class.java) { gate.awaitActive() }
    }

    @Test fun parkedLoaderWakesForReturnOrRelease() {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            for (release in listOf(false, true)) {
                val gate = ReplayGate()
                val ticket = gate.awaitActive()
                gate.park()
                val entered = java.util.concurrent.CountDownLatch(1)
                val result = executor.submit<Boolean> {
                    entered.countDown()
                    try { gate.awaitActive() != ticket } catch (_: java.io.InterruptedIOException) { false }
                }
                assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
                assertFalse(result.isDone)
                if (release) gate.discard() else gate.resume()
                assertEquals(!release, result.get(2, java.util.concurrent.TimeUnit.SECONDS))
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun partialResumeRejectsChangedRangeAndDoesNotRenewOnPark() {
        val partial = headers + mapOf("Content-Length" to listOf("300"),
            "Content-Range" to listOf("bytes 200-499/500"))
        access.opened(url, headers, 0L, stamp)
        access.park()
        stamp += 30_000L
        access.resume()
        assertFalse(access.authorized())
        access.opened(url, partial, 200L, stamp)
        assertTrue(access.authorized())
        access.opened(url, partial, 201L, stamp)
        assertFalse(access.authorized())
    }

    @Test fun failedMetadataProbeNeverAuthorizesBytesAndDoesNotPoisonAValidatedGet() {
        access.opened(url, emptyMap(), 0L, stamp, probe = true)
        assertFalse(access.authorized())
        access.opened(url, headers, 0L, stamp)
        assertTrue(access.authorized())
        access.discard()
        access.resume()
        assertFalse(access.authorized())
    }

    @Test fun restrictedMetadataCannotBeOverriddenByLaterGet() {
        access.opened(url, mapOf("Cache-Control" to listOf("no-store")), 0L, stamp, probe = true)
        access.opened(url, headers, 0L, stamp)
        assertFalse(access.authorized())
    }

    @Test fun renewedUrlCannotReusePreviousAccess() {
        access.opened(url + "2", headers, 0L, stamp)
        assertFalse(access.authorized())
    }
}
