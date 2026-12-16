package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HanimeLoginTest {
    private val profile = "<a id=user-modal-trigger href=/user/7></a><span id=user-modal-name>Test</span>"
    private val requests = mutableListOf<Request>()

    private fun form(extra: String = "", action: String = "/login", token: String = "<input type=hidden name=_token value=fixture>") =
        "<form method=POST action=$action>$token<input name=email><input name=password type=password>$extra</form>"

    private class Reply(val body: String = "", val status: Int = 200, val location: String? = null)

    private suspend fun login(vararg replies: Reply): Profile {
        requests.clear()
        val client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val reply = replies.getOrNull(requests.size) ?: error("Unexpected request")
            requests.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(reply.status)
                .message("Fixture").body(reply.body.toResponseBody()).apply {
                    reply.location?.let { header("Location", it) }
                }.build()
        }.build()
        return hanimeLogin(client, " test@example.invalid ", "fixture + ")
    }

    private suspend fun expectError(label: Int, vararg replies: Reply) {
        try {
            login(*replies)
            error("Unexpected login success")
        } catch (failure: AccountError) {
            assertEquals(label, failure.label)
        }
    }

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

    @Test fun interactiveChallengeNeverSubmitsTheNativeForm() = runTest {
        for (widget in listOf("<div class=h-captcha></div>", "<textarea name=h-captcha-response></textarea>",
            "<div class=cf-turnstile></div>", "<div class=g-recaptcha></div>")) {
            expectError(R.string.account_verify, Reply(form(widget)))
        }
        expectError(R.string.account_verify, Reply("<title>Just a moment...</title>", 403))
    }

    @Test fun missingTokenOrUntrustedFormStopsBeforeSubmission() = runTest {
        expectError(R.string.signin_form_token_error, Reply(form(token = "")))
        for (action in listOf("https://example.invalid/login", "//accounts.google.com/login",
            "http://hanime1.me/login", "https://hanime1.me:8443/login", "/register")) {
            expectError(R.string.signin_form_token_error, Reply(form(action = action)))
        }
        expectError(R.string.signin_form_token_error, Reply("<base href=https://example.invalid/>" + form()))
        expectError(R.string.signin_form_token_error, Reply(form().replace("POST", "GET")))
    }

    @Test fun onlyTheLoginFormControlsTheRequestAndOnlyTheProfileConfirmsIt() = runTest {
        val other = "<form action=/register><input name=cf-turnstile-response><div class=h-captcha></div></form>"
        val controls = "<input name=next type=hidden value=/home><input type=hidden disabled name=skip>" +
            "<input type=checkbox name=remember checked><input type=checkbox name=unchecked>"
        val page = "<meta name=csrf-token content=other>" + other + form(controls, action = "/login?from=app")
        val result = login(Reply(page), Reply(status = 302, location = "/"), Reply(profile + other))
        assertEquals("7", result.id)
        assertEquals(listOf("GET", "POST", "GET"), requests.map { it.method })
        val post = requests[1]
        assertEquals(Site.HANIME.base + "/login?from=app", post.url.toString())
        assertEquals(Site.HANIME.base + "/login", post.header("Referer"))
        assertEquals("fixture", post.header("X-CSRF-TOKEN"))
        val body = post.body as FormBody
        assertEquals(mapOf("_token" to "fixture", "email" to "test@example.invalid", "password" to "fixture + ",
            "next" to "/home", "remember" to "on"), (0 until body.size).associate { body.name(it) to body.value(it) })
    }

    @Test fun invalidLoginDoesNotRequireVerificationEvenWhenFormContainsWidget() = runTest {
        val invalid = form("<div class=h-captcha></div><div class=invalid-feedback>Incorrect password</div>")
        expectError(R.string.signin_form_failed, Reply(form()), Reply(status = 302, location = "/login"), Reply(invalid))
        assertEquals(listOf("GET", "POST", "GET"), requests.map { it.method })
        expectError(R.string.signin_form_failed, Reply(form()), Reply(form()))
        expectError(R.string.signin_form_failed, Reply(form()), Reply(status = 401))
        expectError(R.string.signin_form_token_error, Reply(form()), Reply(status = 419))
        expectError(R.string.account_failure, Reply(form()), Reply(status = 403))
    }

    @Test fun validationResponseCanRequireVerificationAfterPost() = runTest {
        expectError(R.string.account_verify, Reply(form()), Reply(form("<div class=h-captcha></div>")))
        expectError(R.string.account_verify, Reply(form()), Reply("<div class=alert-danger>驗證碼錯誤</div>"))
        expectError(R.string.account_verify, Reply(form()), Reply("""{"errors":{"h-captcha-response":["required"]}}""", 422))
        expectError(R.string.signin_form_failed, Reply(form()), Reply("""{"errors":{"email":["invalid"]}}""", 422))
    }

    @Test fun unconfirmedSessionAndUnsafeRedirectsFailWithoutCredentialReplays() = runTest {
        expectError(R.string.account_failure, Reply(form()), Reply(), Reply())
        expectError(R.string.account_failure, Reply(form()), Reply(status = 302, location = "https://example.invalid/"))
        expectError(R.string.account_failure, Reply(form()), Reply(status = 307, location = "/login"))
        val page = "<meta name=csrf-token content=meta>" + form(token = "")
        assertEquals("7", login(Reply(page), Reply(), Reply(profile)).id)
        assertEquals("meta", requests[1].header("X-CSRF-TOKEN"))
    }
}
