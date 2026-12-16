package com.hanestl.flule34.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoginSubmissionTest {
    @Test fun onlyAnExplicitVerificationResponseContinuesToTheOfficialPage() = runTest {
        val tasks = Tasks(this)
        var opens = 0
        fun submit(label: Int) = tasks.submitLogin(request = { throw AccountError(label) },
            onVerification = { opens++ }) { error("Unexpected success") }
        submit(com.hanestl.flule34.R.string.signin_form_failed)
        runCurrent()
        assertEquals(0, opens)
        assertEquals(com.hanestl.flule34.R.string.signin_form_failed, tasks.error)
        submit(com.hanestl.flule34.R.string.account_verify)
        runCurrent()
        assertEquals(1, opens)
        assertEquals(0, tasks.error)
    }

    @Test fun releasedLoginPageIgnoresLateCompletionAndRedirects() {
        val checks = WebLoginChecks()
        val site = com.hanestl.flule34.Site.HANIME
        val url = site.base + "/login"
        checks.offer(site, true, url)
        val form = requireNotNull(checks.form)
        checks.close()
        checks.onMarker(form, url, "true")
        checks.offer(site, true, site.base + "/")
        checks.close { error("A released page completed login") }
        assertTrue(checks.closed)
        assertTrue(checks.form == null && checks.takeIfIdle(false) == null)
    }

    @Test fun cancelAndConfirmationCanOnlyCloseTheCurrentPageOnce() {
        for (first in listOf("dismiss", "finish")) {
            val checks = WebLoginChecks()
            val callbacks = mutableListOf<String>()
            checks.close {
                callbacks.add(first)
                checks.close { callbacks.add("reentrant") }
            }
            checks.close { callbacks.add("late") }
            assertEquals(listOf(first), callbacks)
        }
    }

    @Test fun submitReadsLastEditEvenWhenTheActionWasCreatedEarlier() {
        val draft = LoginDraft().apply { email = "old@example.invalid"; password = "first" }
        var requests = 0
        val submit = {
            draft.submit({ error("Missing email") }, { error("Missing password") }) { email, password ->
                assertTrue(email == "new@example.invalid" && password == "final ")
                requests++
            }
        }
        draft.email = "new@example.invalid"
        draft.password = "final "
        submit()
        assertEquals(1, requests)
    }

    @Test fun clearingEitherFieldImmediatelyPreventsSubmission() {
        val draft = LoginDraft().apply { email = "offline@example.invalid"; password = "fixture" }
        val missing = mutableListOf<String>()
        fun submit() = draft.submit({ missing.add("email") }, { missing.add("password") }) { _, _ ->
            error("Incomplete draft submitted")
        }
        draft.password = ""
        submit()
        draft.email = "  "
        draft.password = "fixture"
        submit()
        draft.clear()
        submit()
        assertEquals(listOf("password", "email", "email"), missing)
        assertTrue(draft.email.isEmpty() && draft.password.isEmpty())
    }

    @Test fun dismissBeforeSuccessIgnoresLateCallback() = lateResult(false)

    @Test fun dismissBeforeFailureIgnoresLateError() = lateResult(true)

    private fun lateResult(fail: Boolean) = runTest {
        val tasks = Tasks(backgroundScope)
        val release = CompletableDeferred<Unit>()
        var returned = false
        var successes = 0
        tasks.submitLogin(request = {
            withContext(NonCancellable) {
                release.await()
                returned = true
                if (fail) throw java.io.IOException("Offline")
            }
        }) { successes++ }
        runCurrent()
        assertTrue(tasks.busy)
        backgroundScope.cancel()
        release.complete(Unit)
        runCurrent()
        assertTrue(returned)
        assertFalse(tasks.busy)
        assertEquals(0, successes)
        assertEquals(0, tasks.error)
    }

    @Test fun repeatedSubmitWhileBusyCompletesOnlyOnce() = runTest {
        val tasks = Tasks(this)
        val release = CompletableDeferred<Unit>()
        var requests = 0
        var successes = 0
        repeat(2) {
            tasks.submitLogin(request = { requests++; release.await() }) { successes++ }
        }
        runCurrent()
        assertEquals(1, requests)
        assertTrue(tasks.busy)
        release.complete(Unit)
        runCurrent()
        assertFalse(tasks.busy)
        assertEquals(1, successes)
        assertEquals(0, tasks.error)
    }
}
