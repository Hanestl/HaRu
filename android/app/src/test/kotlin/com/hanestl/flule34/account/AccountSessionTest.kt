package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class AccountSessionTest {
    @Test fun staleProfileAndExpiryCannotPublishAfterLoginOrSameOwnerRelogin() = runTest {
        for (next in listOf("B", "A")) {
            val sessions = AccountSession()
            var id: String? = "A"
            val owner = { id }
            val first = sessions.capture(owner)
            val gate = CompletableDeferred<Unit>()
            val read = launch {
                gate.await()
                for (late in listOf("A", null)) {
                    val result = runCatching { sessions.publish(first, owner, late) { id = late } }
                    assertTrue(result.exceptionOrNull() is AccountError)
                }
            }
            sessions.transition(owner) { login ->
                assertTrue(runCatching { sessions.capture(owner) }.isFailure)
                sessions.publish(login, owner, next, renew = true) { id = next }
            }
            gate.complete(Unit)
            read.join()
            assertEquals(next, id)
            assertNotSame(first, sessions.capture(owner))
        }
    }

    @Test fun failedLogoutReleasesOnlyItsOwnSiteAndRetiresOldReads() = runTest {
        val first = AccountSession()
        val second = AccountSession()
        val owner = { "A" }
        val stale = first.capture(owner)
        val other = second.capture(owner)
        val result = runCatching {
            first.transition(owner) {
                assertTrue(runCatching { first.transition(owner) { fail() } }.exceptionOrNull() is AccountError)
                second.check(other, owner)
                rejected()
            }
        }
        assertTrue(result.exceptionOrNull() is AccountError)
        assertNotSame(stale, first.capture(owner))
        assertSame(other, second.capture(owner))
    }

    @Test fun unchangedProfileDoesNotRetireReadsButExternalOwnerChangesDo() {
        val sessions = AccountSession()
        var id = "A"
        val owner = { id }
        val token = sessions.capture(owner)
        sessions.publish(token, owner, id) { fail() }
        sessions.check(token, owner)
        id = "B"
        assertTrue(runCatching { sessions.publish(token, owner, null) { fail() } }.exceptionOrNull() is AccountError)
        assertEquals("B", sessions.capture(owner).owner)
    }

    @Test fun sameOwnerRenewalClearsBothInteractionCachesAndRejectsOldReads() = runTest {
        val h = HanimeInteractionCache()
        val before = h.session { "7" }
        h.loadComments(before, "1") { emptyList() }
        val r = R34Favorites()
        val revision = r.session("7")
        r.change("7", "1", true, null) { }
        h.session(renew = true) { "7" }
        r.session("7", renew = true)
        assertNull(h.comments("7", "1"))
        assertNull(r.cached("7", "1").favorite)
        assertTrue(runCatching { h.checkSession(before) }.exceptionOrNull() is AccountError)
        assertTrue(runCatching { r.listed("7", revision, emptyList()) }.exceptionOrNull() is AccountError)
    }

    @Test fun unknownHomeIsNotEvidenceOfLogout() {
        for (site in Site.entries) {
            assertNull(AccountParser.checkedProfile(site, Jsoup.parse("<a href=/login/>Login</a>")))
            for (body in listOf("", "<h1>Maintenance</h1>", "<a id=user-modal-trigger href=/user/7></a>")) {
                assertTrue(runCatching { AccountParser.checkedProfile(site, Jsoup.parse(body)) }.exceptionOrNull() is AccountError)
            }
        }
    }
}
