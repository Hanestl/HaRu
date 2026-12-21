package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator

class LoginRecoveryTest {
    @Test fun credentialsRoundTripOnlyInTheirOwnSiteAndAccount() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val secret = LoginSecret("fixture@example.invalid", " 密码 +   ")
        val bytes = LoginCipher.seal(key, Site.R34, "12", secret)
        assertFalse(bytes.contentEquals(LoginCipher.seal(key, Site.R34, "12", secret)))
        assertFalse(String(bytes).contains(secret.email))
        assertFalse(secret.toString().contains(secret.password))
        val result = LoginCipher.open(key, Site.R34, "12", bytes)
        assertEquals(secret.email, result.email)
        assertEquals(secret.password, result.password)
        assertTrue(runCatching { LoginCipher.open(key, Site.HANIME, "12", bytes) }.isFailure)
        assertTrue(runCatching { LoginCipher.open(key, Site.R34, "13", bytes) }.isFailure)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertTrue(runCatching { LoginCipher.open(key, Site.R34, "12", bytes) }.isFailure)
    }

    @Test fun cooldownIncludesBackwardsClockAndSurvivesRestoringTimestamp() {
        assertTrue(mayRecover(0L, 100L))
        assertFalse(mayRecover(100L, 90L))
        assertFalse(mayRecover(100L, 100L + 899_999L))
        assertTrue(mayRecover(100L, 100L + 900_000L))
    }

    @Test fun overlappingChecksCoalesceAndForgetCancelsLatePublication() = runTest {
        val first = LoginGate()
        val other = LoginGate()
        val started = CompletableDeferred<Unit>()
        var applied = 0
        val job = launch {
            first.recover {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    first.publish { applied++ }
                }
            }
        }
        started.await()
        first.recover { fail("second login on same site") }
        other.recover { other.publish { applied += 10 } }
        first.manual { assertEquals(10, applied) }
        job.join()
        assertEquals(10, applied)
        first.openForm()
        first.recover { fail("interactive login takes precedence") }
        first.closeForm()
        first.recover { first.publish { applied++ } }
        assertEquals(11, applied)
    }

    @Test fun sameOwnerReloginInvalidatesThePreviousProbeBeforeSubmitting() = runTest {
        val sessions = AccountSession()
        val owner = { "12" }
        val probe = sessions.capture(owner)
        sessions.transition(owner) { active -> sessions.publish(active, owner, "12", renew = true) {} }
        val result = runCatching { sessions.transition(owner, probe) { fail("stale credentials") } }
        assertTrue(result.exceptionOrNull() is AccountError)
    }

    @Test fun temporarySessionOnlyReachesSharedCookieJarOnExplicitPublication() {
        val site = "https://example.invalid/".toHttpUrl()
        val original = object : CookieJar {
            var values = listOf(Cookie.parse(site, "sid=old; Path=/")!!)
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { values = cookies }
            override fun loadForRequest(url: HttpUrl) = values
        }
        val stage = RecoveryCookies(original)
        stage.saveFromResponse(site, listOf(Cookie.parse(site, "sid=new; Path=/")!!))
        assertEquals("new", stage.loadForRequest(site).single().value)
        assertEquals("old", original.values.single().value)
        stage.publish()
        assertEquals("new", original.values.single().value)
        val discard = RecoveryCookies(original)
        discard.saveFromResponse(site, listOf(Cookie.parse(site, "sid=expired; Max-Age=0; Path=/")!!))
        assertTrue(discard.loadForRequest(site).isEmpty())
        assertEquals("new", original.values.single().value)
    }
}
