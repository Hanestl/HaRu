package com.hanestl.flule34.account

import com.hanestl.flule34.R
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Test

class HanimeLoginTest {
    private fun form(extra: String = "", token: String = "<input type=hidden name=_token value=fixture>") =
        Jsoup.parse("<form method=POST action=/login>$token<input name=email><input name=password>$extra</form>")

    private fun profile() = Jsoup.parse(
        "<a id=user-modal-trigger href=/user/7></a><span id=user-modal-name>Test</span>",
    )

    private suspend fun expectError(label: Int, login: suspend () -> Profile) {
        try {
            login()
            error("Unexpected login success")
        } catch (failure: AccountError) {
            assertEquals(label, failure.label)
        }
    }

    @Test fun preflightOnlyOffersFieldsForAnOrdinaryLoginForm() = runTest {
        assertEquals(false, canUseHanimeForm { form("<div class=h-captcha></div>") })
        assertEquals(false, canUseHanimeForm { throw AccountError(R.string.account_verify) })
        assertEquals(false, canUseHanimeForm { form(token = "") })
        assertEquals(true, canUseHanimeForm { form() })
    }

    @Test fun interactiveChallengeNeverSubmitsTheNativeForm() = runTest {
        for (widget in listOf("<div class=h-captcha></div>", "<textarea name=h-captcha-response></textarea>",
            "<div class=cf-turnstile></div>")) {
            expectError(R.string.account_verify) {
                hanimeLogin({ form(widget) }) { error("Unexpected POST") }
            }
        }
    }

    @Test fun missingTokenStopsBeforeSubmission() = runTest {
        expectError(R.string.signin_form_token_error) {
            hanimeLogin({ form(token = "") }) { error("Unexpected POST") }
        }
    }

    @Test fun plainFormUsesItsOwnTokenAndVerifiesTheHomePage() = runTest {
        val requests = mutableListOf<String>()
        val result = hanimeLogin({ path ->
            requests.add(path)
            if (path == "/login") form().apply { head().append("<meta name=csrf-token content=other>") }
            else profile()
        }) { token ->
            assertEquals("fixture", token)
            requests.add("submit")
            Jsoup.parse("")
        }
        assertEquals(listOf("/login", "submit", "/"), requests)
        assertEquals("7", result.id)
    }

    @Test fun unconfirmedSessionDoesNotImplyIncorrectCredentials() = runTest {
        expectError(R.string.account_failure) {
            hanimeLogin({ form() }) { Jsoup.parse("") }
        }
        expectError(R.string.account_failure) {
            hanimeLogin({ form() }) { throw AccountError(R.string.account_failure) }
        }
    }

    @Test fun redirectBackToLoginOrLateChallengeOffersWebVerification() = runTest {
        expectError(R.string.account_verify) {
            hanimeLogin({ form() }) { throw AccountError(R.string.account_required) }
        }
        expectError(R.string.account_verify) {
            hanimeLogin({ form() }) { form("<div class=h-captcha></div>") }
        }
    }
}
