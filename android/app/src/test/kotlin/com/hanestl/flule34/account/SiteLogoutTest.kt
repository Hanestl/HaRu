package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.network.SessionCookies
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class SiteLogoutTest {
    @Test fun localLogoutRetiresReadsAndPreservesTheOtherSite() = runTest {
        for (site in Site.entries) {
            val sessions = Site.entries.associateWith { AccountSession() }
            val gates = Site.entries.associateWith { LoginGate() }
            val owners = Site.entries.associateWith<Site, String?> { "7" }.toMutableMap()
            val automatic = Site.entries.associateWith { true }.toMutableMap()
            val current = sessions.getValue(site)
            val owner = { owners[site] }
            val before = current.capture(owner)
            val other = Site.entries.single { it != site }
            val untouched = sessions.getValue(other).capture { owners[other] }
            val calls = mutableListOf<String>()
            gates.getValue(site).logout(current, owner, "7", {
                automatic[site] = false
                calls += "disable"
            }) { token ->
                assertTrue(runCatching { current.check(before, owner) }.exceptionOrNull() is AccountError)
                calls += "clear"
                current.publish(token, owner, null, renew = true) { owners[site] = null }
            }
            assertEquals(listOf("disable", "clear"), calls)
            assertNull(current.capture(owner).owner)
            assertFalse(automatic.getValue(site))
            assertTrue(automatic.getValue(other))
            assertSame(untouched, sessions.getValue(other).capture { owners[other] })
            val stale = runCatching { current.publish(before, owner, "7") { fail("late login") } }
            assertTrue(stale.exceptionOrNull() is AccountError)
        }
    }

    @Test fun logoutCancelsRecoveryBeforeClearingEvenDuringSignIn() = runTest {
        val gate = LoginGate()
        val sessions = AccountSession()
        var id: String? = "7"
        val owner = { id }
        val started = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val job = launch {
            gate.recover {
                sessions.transition(owner) {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        gate.publish { calls += "late cookie" }
                    }
                }
            }
        }
        started.await()
        gate.logout(sessions, owner, "7", { calls += "disabled" }) { token ->
            sessions.publish(token, owner, null) { id = null; calls += "cleared" }
        }
        job.join()
        assertNull(id)
        assertEquals(listOf("disabled", "cleared"), calls)
    }

    @Test fun delayedCookieResponseCannotReplaceANewWebSessionOrAffectAnotherSite() {
        val sessions = Site.entries.associateWith { AccountSession() }
        val values = mutableMapOf<HttpUrl, List<Cookie>>()
        val jar = SessionCookies(object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { values[url] = cookies }
            override fun loadForRequest(url: HttpUrl) = values[url].orEmpty()
        }, sessions)
        val first = Site.HANIME.base.toHttpUrl()
        val second = Site.R34.base.toHttpUrl()
        fun store(url: HttpUrl, value: String) {
            jar.saveFromResponse(url, listOf(checkNotNull(Cookie.parse(url, "fixture=$value; Path=/"))))
        }
        // End the chain in memory, before any transport is reached.
        fun exchange(action: () -> Unit) {
            val client = OkHttpClient.Builder().cookieJar(jar).addInterceptor(jar).addInterceptor { chain ->
                action()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                    .message("fixture").body("".toResponseBody()).build()
            }.build()
            client.newCall(Request.Builder().url(first).build()).execute().close()
        }
        val session = sessions.getValue(Site.HANIME)
        var id: String? = "7"
        val owner = { id }
        val old = session.capture(owner)
        exchange {
            store(first, "original")
            assertEquals("original", jar.loadForRequest(first).single().value)
            session.publish(old, owner, null) { id = null; values.remove(first) }
            store(first, "expired")
            assertFalse(values.containsKey(first))
            exchange { store(first, "new") }
            assertTrue(jar.loadForRequest(first).isEmpty())
            store(first, "stale")
            store(second, "other")
        }
        assertEquals("new", jar.loadForRequest(first).single().value)
        assertEquals("other", jar.loadForRequest(second).single().value)
    }

    @Test fun staleLogoutCannotClearTheReplacementAccount() = runTest {
        val sessions = AccountSession()
        val result = runCatching {
            LoginGate().logout(sessions, { "8" }, "7", { fail("changed recovery") }) { fail("cleared cookies") }
        }
        assertTrue(result.exceptionOrNull() is AccountError)
        assertEquals("8", sessions.capture { "8" }.owner)
    }
}
