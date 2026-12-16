package com.hanestl.flule34.account

import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SiteLogoutTest {
    @Test fun expiredSessionDuringEitherRequestCompletesWithoutAnotherRead() = runTest {
        for (expiredPath in listOf("/logout", "/")) {
            val calls = mutableListOf<String>()
            logoutSite(Site.HANIME, { path ->
                calls.add(path)
                if (path == expiredPath) requireLogin()
                ""
            }) { calls.add("clear") }
            val expected = if (expiredPath == "/logout") listOf("/logout", "clear")
                else listOf("/logout", "/", "clear")
            assertEquals(expected, calls)
        }
    }

    @Test fun bothSitesCheckTheAnonymousHomeBeforeClearing() = runTest {
        for ((site, endpoint) in listOf(Site.HANIME to "/logout", Site.R34 to "/logout/")) {
            val calls = mutableListOf<String>()
            logoutSite(site, { path ->
                calls.add(path)
                "<a href=/login>Sign in</a>"
            }) { calls.add("clear") }
            assertEquals(listOf(endpoint, "/", "clear"), calls)
        }
    }

    @Test fun offlineOrChallengedSessionIsNotTreatedAsExpired() = runTest {
        for (failure in listOf(IOException(), AccountError(R.string.account_verify))) {
            try {
                logoutSite(Site.HANIME, { path ->
                    if (path == "/") throw failure
                    ""
                }) { error("Unexpected cleanup") }
                error("Unexpected success")
            } catch (error: IOException) {
                assertSame(failure, error)
            }
        }
    }

    @Test fun emptyResponseOrStillAuthenticatedHomeDoesNotClearLocalAccount() = runTest {
        val profile = "<a id=user-modal-trigger href=/user/7></a><span id=user-modal-name>Test</span>"
        for (home in listOf("", profile)) {
            try {
                logoutSite(Site.HANIME, { home }) { error("Unexpected cleanup") }
                error("Unexpected success")
            } catch (error: AccountError) {
                assertEquals(R.string.account_failure, error.label)
            }
        }
    }
}
