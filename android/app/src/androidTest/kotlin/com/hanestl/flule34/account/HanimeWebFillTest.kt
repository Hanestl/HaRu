package com.hanestl.flule34.account

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import com.hanestl.flule34.Site
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test

// All documents and values are synthetic. Network loads are disabled before parsing any HTML.
class HanimeWebFillTest {
    @get:Rule val ui = createComposeRule()
    private val page = Site.HANIME.base + "/login"
    private val draft = LoginDraft().apply { email = "example@example.invalid"; password = "test-only" }
    private val fill = requireNotNull(draft.webVerification(Site.HANIME))
    private val checks = WebLoginChecks()
    private val form = """
        <form method="post" action="/login" onsubmit="window.sent=true;return false">
          <input name="email" type="email" oninput="window.changed++">
          <input name="password" type="password" oninput="window.changed++">
        </form>
    """.trimIndent()
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun load(body: String, observe: Boolean = false) {
        val loaded = CountDownLatch(1)
        val visible = mutableStateOf<WebView?>(null)
        ui.setContent {
            if (observe) ObserveLoginForm(visible.value, checks, fill) { false }
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                WebView(context).apply {
                    web = this
                    settings.blockNetworkLoads = true
                    settings.javaScriptEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (url != page) return
                            checks.offer(Site.HANIME, true, url)
                            visible.value = view
                            loaded.countDown()
                        }
                    }
                    val html = "<script>window.changed=0;window.sent=false</script><body>$body</body>"
                    loadDataWithBaseURL(page, html, "text/html", "UTF-8", page)
                }
            }, onRelease = { fill.close(); checks.close(); it.destroy() })
        }
        check(loaded.await(10, TimeUnit.SECONDS))
    }

    private fun expect(script: String) {
        val result = AtomicBoolean()
        val finished = CountDownLatch(1)
        ui.runOnUiThread {
            web.evaluateJavascript(script) { result.set(it == "true"); finished.countDown() }
        }
        check(finished.await(5, TimeUnit.SECONDS) && result.get())
    }

    private fun waitForFill() {
        val received = AtomicBoolean()
        ui.waitUntil(timeoutMillis = 10_000) {
            ui.runOnUiThread {
                web.evaluateJavascript("window.changed === 2 && !window.sent") { received.set(it == "true") }
            }
            received.get()
        }
    }

    @Test fun directHandoffUsesOnlyCompleteHanimeDraft() {
        check(draft.webVerification(Site.R34) == null)
        check(LoginDraft().apply { email = draft.email }.webVerification(Site.HANIME) == null)
        load(form, observe = true)
        waitForFill()
        ui.runOnIdle { fill.prepare(web) { error("second attempt") } }
    }

    @Test fun delayedMountAfterPageFinishedIsFilledWithoutSubmitting() {
        load("<template id=late>$form</template>", observe = true)
        // Make sure the observer has already probed once before mounting the form.
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(1_200)
        expect("document.body.appendChild(document.getElementById('late').content.cloneNode(true)); true")
        waitForFill()
    }

    @Test fun rejectsForeignActionOverridesHiddenFormsAndFrames() {
        load(form.replace("/login", "https://example.invalid/login") +
            form.replace("</form>", "<button formaction='/register'></button></form>") +
            form.replace("<form", "<form hidden") +
            "<iframe srcdoc='$form'></iframe>")
        probeAndWait()
        expect("window.changed === 0 && !window.sent")
        // A valid form appearing next must still be eligible.
        expect("document.querySelector('form[hidden]').remove(); document.forms[0].action='/login'; true")
        ui.runOnIdle { fill.prepare(web) { true } }
        waitForFill()
    }

    private fun probeAndWait() {
        val probed = CountDownLatch(2)
        ui.runOnIdle { fill.prepare(web) { probed.countDown(); true } }
        check(probed.await(5, TimeUnit.SECONDS))
    }

    @Test fun occupiedPasswordStopsFurtherAttempts() {
        load(form.replace("<input name=", "<input value='existing' name="))
        probeAndWait()
        ui.runOnIdle { fill.prepare(web) { error("already occupied") } }
        expect("window.changed === 0 && !window.sent")
    }

    @Test fun closeOrNavigationPreventsLateWebMessage() {
        load(form)
        ui.runOnIdle {
            fill.prepare(web) { true }
            fill.close()
            fill.prepare(web) { error("closed") }
            val leaving = requireNotNull(draft.webVerification(Site.HANIME))
            leaving.onNavigation("https://accounts.google.com/login")
            leaving.onNavigation(page)
            leaving.prepare(web) { error("left login") }
            val old = requireNotNull(draft.webVerification(Site.HANIME))
            draft.editEmail("other@example.invalid")
            old.prepare(web) { error("changed draft") }
        }
        expect("window.changed === 0 && !window.sent")
    }
}
