package com.hanestl.flule34.network

import android.content.Context
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.DiagnosticEvent
import android.webkit.CookieManager
import com.hanestl.flule34.Site
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import com.hanestl.flule34.R
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 " +
    "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

private val siteHosts = Site.values().map { it.base.toHttpUrl().host }
private fun HttpUrl.isSite() = isHttps && siteHosts.any { host == it || host.endsWith(".$it") }

private class BrowserCookies : CookieJar {
    private val manager by lazy { CookieManager.getInstance() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!url.isSite() || cookies.isEmpty()) return
        for (cookie in cookies) manager.setCookie(url.toString(), cookie.toString())
        manager.flush()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!url.isSite()) return emptyList()
        return manager.getCookie(url.toString()).orEmpty().split(';').mapNotNull { Cookie.parse(url, it.trim()) }
    }
}

internal fun OkHttpClient.Builder.withSiteHeaders(): OkHttpClient.Builder = this
    .addInterceptor { chain ->
        val original = chain.request()
        val request = original.newBuilder().apply {
            if (original.header("User-Agent") == null) header("User-Agent", USER_AGENT)
            if (original.url.host == Site.HANIME.base.toHttpUrl().host && original.header("Accept-Language") == null) {
                header("Accept-Language", "en-US,en;q=0.9")
            }
        }.build()
        chain.proceed(request)
    }

fun createClient(context: Context): OkHttpClient = OkHttpClient.Builder()
    .cookieJar(BrowserCookies())
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .withSiteHeaders()
    .addInterceptor { chain ->
        val app = context.applicationContext as? HaruApp
        try {
            chain.proceed(chain.request()).also { response ->
                if (response.code >= 400) app?.logEvent(DiagnosticEvent.HTTP_FAILURE, response.code)
            }
        } catch (failure: IOException) {
            if (!chain.call().isCanceled()) app?.logEvent(DiagnosticEvent.NETWORK_FAILURE)
            throw failure
        }
    }.build()

class VerificationRequired(val url: String) : IOException("Verification required")
class HttpFailure(val status: Int, val retryAfterMs: Long? = null) : IOException("HTTP $status")

internal enum class LoadIssue(val messageId: Int) {
    GENERIC(R.string.feed_failed), VERIFY(R.string.feed_failed),
    SECURE(R.string.feed_secure_error), TIMEOUT(R.string.feed_timeout), UNREACHABLE(R.string.feed_unreachable),
}

internal fun Exception.loadIssue(): LoadIssue = when (this) {
    is VerificationRequired -> LoadIssue.VERIFY
    is javax.net.ssl.SSLException -> LoadIssue.SECURE
    is java.net.SocketTimeoutException -> LoadIssue.TIMEOUT
    is java.net.UnknownHostException, is java.net.ConnectException -> LoadIssue.UNREACHABLE
    else -> LoadIssue.GENERIC
}

internal fun isChallenge(html: String): Boolean {
    val markers = listOf("just a moment", "attention required", "cloudflare", "checking your browser",
        "verify you are human", "you have been blocked", "cf-turnstile-response")
    if (markers.none { html.contains(it, ignoreCase = true) }) return false
    val document = Jsoup.parse(html)
    val title = document.title().lowercase()
    val body = document.body().text().lowercase()
    return markers.take(3).any { it in title } || markers.slice(3..5).any { it in body } ||
        document.selectFirst("input[name=cf-turnstile-response]") != null
}

internal fun retryAfterMs(header: String?, now: Long = System.currentTimeMillis()): Long? {
    if (header.isNullOrBlank()) return null
    val seconds = header.trim().toLongOrNull()
    if (seconds != null) return if (seconds in 0..Long.MAX_VALUE / 1000) seconds * 1000 else null
    val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
    return try { date.parse(header)?.let { (it.time - now).coerceAtLeast(0) } }
    catch (_: java.text.ParseException) { null }
}

internal class PageResponse(response: Response) {
    val code = response.code
    val headers: Headers = response.headers
    val isRedirect = response.isRedirect
    val isSuccessful = response.isSuccessful
    val body = response.body.string()
}

// One exchange only. Keep cancellation wired to the call through the entire body read.
internal suspend fun Call.readPage(): PageResponse = suspendCancellableCoroutine { pending ->
    pending.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { pending.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            try {
                val result = response.use(::PageResponse)
                pending.resume(result)
            } catch (e: IOException) { pending.resumeWithException(e) }
        }
    })
}

internal suspend fun OkHttpClient.getPage(url: HttpUrl, page: Int = 1): String {
    val request = Request.Builder().url(url)
        .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8").build()
    var attempt = 0
    while (true) {
        val response = newCall(request).readPage()
        if (response.code == 404 && page > 1) return ""
        if (isChallenge(response.body)) throw VerificationRequired(url.toString())
        if (response.code in 200..299) return response.body
        val retry = retryAfterMs(response.headers["Retry-After"])
        if (attempt >= 2 || response.code !in setOf(429, 500, 502, 503, 504) || (retry ?: 0L) > 2000L) {
            throw HttpFailure(response.code, retry)
        }
        delay(retry ?: (250L shl attempt))
        attempt++
    }
}
