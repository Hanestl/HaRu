package com.hanestl.flule34.network

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class HanimeStartupTest {
    private val form = "<form method=post action=/login><input name=email><input name=password>"
    private val widget = "<div class=cf-turnstile></div>"
    private val visited = mutableListOf<String>()
    private class Reply(val html: String = "", val code: Int = 200, val challenge: Boolean = false)
    private fun run(vararg replies: Reply) = runBlocking {
        visited.clear()
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.method == "GET" && request.url.isHttps && request.url.host == "hanime1.me")
            val reply = replies.getOrNull(visited.size)
            visited.add(request.url.encodedPath)
            if (reply == null) throw IOException("offline")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(reply.code)
                .message("fixture").body(reply.html.toResponseBody()).apply {
                    if (reply.challenge) header("cf-mitigated", "challenge")
                    if (reply.code == 302) header("Location", "https://example.invalid/redirect")
                }.build()
        }.build().startupChallenge()
    }

    @Test fun homeChallengeStopsImmediately() {
        assertEquals(HanimePage.HOME, run(Reply(code = 403, challenge = true)))
        assertEquals(listOf("/"), visited)
        assertEquals(HanimePage.HOME, run(Reply("<title>Just a moment...</title>", 503)))
        assertEquals(HanimePage.HOME, run(Reply("<form id=challenge-form></form>")))
    }

    @Test fun loginChallengeEvenWhenHomeAlreadyShowsTheMember() {
        val home = Reply("<a id=user-modal-trigger href=/user/42></a><span id=user-modal-name>Demo</span>")
        assertEquals(HanimePage.LOGIN, run(home, Reply(form + widget + "</form>")))
        assertEquals(listOf("/", "/login"), visited)
        assertEquals(HanimePage.LOGIN, run(home, Reply(code = 403, challenge = true)))
    }

    @Test fun guestAndRegistrationWidgetsAreNotChallenges() {
        val other = "<form action=/register>$widget</form>"
        assertNull(run(Reply(other), Reply(other + form + "</form>")))
        assertNull(run(Reply(), Reply(form.replace("/login", "https://example.invalid/login") + widget + "</form>")))
        assertNull(run(Reply(), Reply(code = 302)))
        assertEquals(listOf("/", "/login"), visited)
    }

    @Test fun failuresAndLimitsNeverPromptOrRetry() {
        for (reply in listOf(Reply(code = 403), Reply(code = 429, challenge = true),
            Reply("<title>Cloudflare error</title>", 503), Reply(code = 500), Reply(code = 401))) {
            assertNull(run(reply))
            assertEquals(listOf("/"), visited)
        }
        assertNull(run())
        assertEquals(listOf("/"), visited)
    }
}
