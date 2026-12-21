package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.network.PageResponse
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class HanimeLogoutTest {
    private val guest = "<a href=/login>Sign in</a>"
    private fun reply(path: String, body: String = "", status: Int = 200, location: String? = null) =
        Response.Builder().request(Request.Builder().url(Site.HANIME.base + path).build())
            .protocol(Protocol.HTTP_1_1).code(status).message("Fixture").body(body.toResponseBody())
            .apply { location?.let { header("Location", it) } }.build().use { PageResponse(it) }

    @Test fun directConfirmationDoesNotNeedASecondRequest() = runTest {
        for (response in listOf(reply("/logout", guest), reply("/logout", status = 401),
            reply("/logout", status = 302, location = "/login?next=/"))) {
            assertTrue(confirmHanimeLogout { assertEquals("/logout", it); response })
        }
    }

    @Test fun homeRedirectIsCheckedOnlyOnceAndEmbeddedRegistrationWidgetIsHarmless() = runTest {
        val paths = mutableListOf<String>()
        assertTrue(confirmHanimeLogout { path ->
            paths.add(path)
            if (path == "/logout") reply(path, status = 302, location = "/")
            else reply(path, guest + "<form action=/register><input name=cf-turnstile-response></form>")
        })
        assertEquals(listOf("/logout", "/"), paths)
    }

    @Test fun failuresNeverClaimWebsiteConfirmedOrReplayTheMutation() = runTest {
        for (response in listOf(reply("/logout", guest, 419), reply("/logout", guest, 403),
            reply("/logout", status = 302, location = "https://other.invalid/login"),
            reply("/logout", status = 302, location = "/logout"),
            reply("/logout", "<title>Just a moment</title>$guest"), reply("/logout", guest, 500))) {
            assertFalse(confirmHanimeLogout { assertEquals("/logout", it); response })
        }
        assertFalse(confirmHanimeLogout { throw IOException() })
        for (body in listOf("", "<a id=user-modal-trigger href=/user/7></a>$guest",
            "<a href=/logout>Logout</a>$guest", "<a href=https://other.invalid/login>Login</a>")) {
            assertFalse(confirmHanimeLogout { reply(it, body) })
        }
        val absolute = "<form action='${Site.HANIME.base}/logout/?test=1'></form>$guest"
        assertFalse(confirmHanimeLogout { reply(it, absolute) })
        val result = runCatching { confirmHanimeLogout { throw CancellationException() } }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }

    @Test fun localChoiceIsExplicitAndDoesNotRepeatTheRequest() = runTest {
        for (local in listOf(true, false)) {
            val sessions = AccountSession()
            val owner = { "7" }
            val calls = mutableListOf<String>()
            suspend fun logout(pending: AccountSession.Token?, onlyDevice: Boolean) =
                sessions.hanimeLogout(owner, "7", pending, onlyDevice, { calls.add("disable") }, {
                    calls.add("remote")
                    pending != null
                }) { calls.add("clear") }
            assertTrue(runCatching { logout(null, true) }.exceptionOrNull() is IllegalArgumentException)
            val choice = checkNotNull(logout(null, false))
            assertEquals(listOf("disable", "remote"), calls)
            calls.clear()
            assertNull(logout(choice, local))
            assertEquals(if (local) listOf("disable", "clear") else listOf("disable", "remote", "clear"), calls)
            assertTrue(runCatching { logout(choice, local) }.exceptionOrNull() is AccountError)
        }
    }

    @Test fun pendingChoiceRejectsOldReadsAndCannotSignOutANewLogin() = runTest {
        for (next in listOf("7", "8")) {
            val sessions = AccountSession()
            var id = "7"
            val owner = { id }
            val initial = sessions.capture(owner)
            val pending = sessions.transition(owner) { sessions.pendingLogout(it, owner) }
            assertTrue(runCatching { sessions.check(initial, owner) }.exceptionOrNull() is AccountError)
            assertSame(pending, sessions.capture(owner))
            sessions.transition(owner) { active ->
                sessions.publish(active, owner, next, renew = true) { id = next }
            }
            val obsolete = runCatching { sessions.transition(owner, pending) { fail() } }
            assertTrue(obsolete.exceptionOrNull() is AccountError)
            assertEquals(next, id)
        }
    }
}
