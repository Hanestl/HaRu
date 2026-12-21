package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException

internal enum class HanimePage(val path: String) { HOME("/"), LOGIN("/login") }

// This foreground probe is independent of both speculative reads and login recovery.
// Never follow a redirect or submit a form. In particular, a 403 alone proves nothing.
internal suspend fun OkHttpClient.startupChallenge(): HanimePage? = withContext(Dispatchers.IO) {
    // Observe the current site session without accepting a session change on a speculative response.
    val session = cookieJar
    val transport = newBuilder().followRedirects(false).retryOnConnectionFailure(false)
        .cookieJar(object : CookieJar by session {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        }).build()
    withTimeoutOrNull(10_000L) {
        for (page in HanimePage.entries) {
            currentCoroutineContext().ensureActive()
            val request = Request.Builder().url(Site.HANIME.base + page.path)
                .header("Cache-Control", "no-cache, no-store").build()
            val response = try {
                transport.newCall(request).readPage()
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                return@withTimeoutOrNull null
            }
            if (response.route.singleOrNull() != request.url || response.code == 429) return@withTimeoutOrNull null
            if (response.isRedirect) continue
            if (response.headers["cf-mitigated"].equals("challenge", ignoreCase = true)) return@withTimeoutOrNull page
            if (response.code !in setOf(200, 403, 503)) return@withTimeoutOrNull null
            if (startupChallengePage(response.body, page)) return@withTimeoutOrNull page
            if (!response.isSuccessful) return@withTimeoutOrNull null
        }
        null
    }
}

internal fun startupChallengePage(html: String, page: HanimePage): Boolean {
    val doc = Jsoup.parse(html, Site.HANIME.base + page.path)
    if (doc.selectFirst("#challenge-form, #cf-challenge-running, #cf-please-wait") != null) return true
    val title = doc.title().trim().lowercase()
    if (title.startsWith("just a moment") || title.startsWith("attention required! | cloudflare") ||
        title.startsWith("checking your browser") || title.startsWith("verify you are human")) return true
    // Registration widgets and login modals embedded in an otherwise normal home page are unrelated.
    if (page != HanimePage.LOGIN) return false
    return doc.select("form[method=post]:has(input[name=email]):has(input[name=password])").any { form ->
        val action = if (form.attr("action").isBlank()) doc.location() else form.absUrl("action")
        action.substringBefore('?').trimEnd('/') == Site.HANIME.base + "/login" &&
            form.selectFirst("input[name=password_confirmation]") == null &&
            form.selectFirst(".cf-turnstile, .h-captcha, .g-recaptcha, " +
                "[name=cf-turnstile-response]:not([disabled]), [name=h-captcha-response]:not([disabled]), " +
                "[name=g-recaptcha-response]:not([disabled])") != null
    }
}
