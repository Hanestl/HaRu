package com.hanestl.flule34.account

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTransportTest {
    @Test fun cancellingAccountReadCancelsTheUnderlyingCall() = kotlinx.coroutines.runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<okhttp3.Call>()
        val release = java.util.concurrent.CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(chain.call())
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            throw java.io.IOException("Offline")
        }.build().accountClient()
        val job = launch { client.accountPage(Request.Builder().url("https://example.invalid/").build()) }
        try {
            val call = kotlinx.coroutines.withTimeout(5_000) { started.await() }
            job.cancel()
            assertTrue(call.isCanceled())
            job.join()
            assertTrue(job.isCancelled)
        } finally {
            release.countDown()
            job.cancel()
        }
    }

    @Test fun accountWriteIsNotReplayedEvenWhenServerRequestsImmediateRetry() = runTest {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(200))
            val request = Request.Builder().url(server.url("/test")).post(FormBody.Builder().build()).build()
            val result = OkHttpClient().accountClient().accountPage(request)
            assertEquals(503, result.code)
            assertEquals(1, server.requestCount)
        }
    }
}
