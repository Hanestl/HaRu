package com.hanestl.flule34.account

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.viewinterop.AndroidView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import org.junit.Rule
import org.junit.Test

class LoginSheetTest {
    @get:Rule val ui = createComposeRule()

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun show(site: Site) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val empty = LoginVault(context, site, "fixture.login.empty")
        ui.setContent {
            MaterialTheme { LoginSheet(site, { error("unexpected dismissal") }, { error("unexpected login") }, empty) }
        }
        ui.onNodeWithTag("signin-${site.name}").assertIsDisplayed()
    }

    @Test fun ruleFormValidatesBeforeNetworkAndTogglesVisibility() {
        show(Site.R34)
        ui.onNodeWithText(label(R.string.signin_form_forgot)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_web)).assertDoesNotExist()
        ui.onNodeWithContentDescription(label(R.string.signin_form_show)).performClick()
        ui.onNodeWithContentDescription(label(R.string.signin_form_hide)).performClick()
        ui.onNodeWithText(label(R.string.account_login)).performClick()
        ui.onNodeWithText(label(R.string.signin_form_need_email)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_need_password)).assertExists()
    }

    @Test fun hanimeShowsNativeFieldsAndValidatesLocallyAlongsideOfficialLogin() {
        show(Site.HANIME)
        ui.onNodeWithTag("signin-email").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithTag("signin-password").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithTag("signin-submit").performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.signin_form_need_email)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_need_password)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_web)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_register)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_forgot)).assertDoesNotExist()
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Test fun verificationPrefillsOnlyTheOfficialFormOnceWithoutSubmitting() {
        val draft = LoginDraft().apply { email = "offline@example.invalid"; password = "fixture + " }
        val verification = HanimeVerification(draft)
        val page = Site.HANIME.base + "/login"
        val loaded = CountDownLatch(1)
        lateinit var web: WebView
        ui.setContent {
            AndroidView(factory = { context ->
                WebView(context).apply {
                    web = this
                    settings.blockNetworkLoads = true
                    settings.javaScriptEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (url == page) loaded.countDown()
                        }
                    }
                    val html = """
                        <form action="https://example.invalid/login" method="post">
                          <input name=email><input name=password type=password>
                        </form>
                        <form action="/login" method="post" onsubmit="window.sent=true;return false">
                          <input name=email><input name=password type=password oninput="window.filled=true">
                        </form>
                    """
                    loadDataWithBaseURL(page, html, "text/html", "UTF-8", page)
                }
            }, onRelease = { verification.close(); it.destroy() })
        }
        check(loaded.await(10, TimeUnit.SECONDS))
        ui.runOnIdle { verification.prepare(web) { true } }
        // Same-document hash changes do not reliably trigger WebView history callbacks.
        val filled = AtomicBoolean()
        ui.waitUntil(timeoutMillis = 10_000) {
            if (!filled.get()) {
                ui.runOnUiThread {
                    web.evaluateJavascript("window.filled === true") { filled.set(it == "true") }
                }
            }
            filled.get()
        }
        val verified = CountDownLatch(1)
        ui.runOnIdle {
            web.evaluateJavascript("""
                !window.sent && !document.forms[0].password.value && !document.forms[0].email.value &&
                document.forms[1].email.value === "offline@example.invalid" &&
                document.forms[1].password.value === "fixture + "
            """) { if (it == "true") verified.countDown() }
        }
        check(verified.await(5, TimeUnit.SECONDS))
        ui.runOnIdle { verification.prepare(web) { error("A second fill was attempted") } }
    }
}
