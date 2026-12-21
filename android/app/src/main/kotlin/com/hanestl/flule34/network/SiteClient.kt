package com.hanestl.flule34.network

import android.content.Context
import com.hanestl.flule34.HaruApp
import com.hanestl.flule34.DiagnosticEvent
import android.webkit.CookieManager
import com.hanestl.flule34.Site
import com.hanestl.flule34.account.AccountSession
import com.hanestl.flule34.account.accountSessions
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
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

private val siteHosts = Site.entries.associateWith { it.base.toHttpUrl().host }
private fun HttpUrl.cookieSite(): Site? = if (!isHttps) null else siteHosts.entries.firstOrNull { (_, domain) ->
    host == domain || host.endsWith(".$domain")
}?.key

// OkHttp invokes CookieJar on the interceptor thread, but only passes it a URL, not the
// request. Keep each call’s original generations across redirects, including nested calls.
internal class SessionCookies(
    private val store: CookieJar, private val sessions: Map<Site, AccountSession> = accountSessions,
) : CookieJar, Interceptor {
    private val inFlight = ThreadLocal<Map<Site, AccountSession.Token>>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val previous = inFlight.get()
        inFlight.set(sessions.mapValues { it.value.cookieToken() })
        return try {
            chain.proceed(chain.request())
        } finally {
            if (previous == null) inFlight.remove() else inFlight.set(previous)
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val site = url.cookieSite() ?: return
        val session = sessions.getValue(site)
        // Explicit publication from a verified recovery runs outside the HTTP call.
        val token = inFlight.get()?.getValue(site) ?: session.cookieToken()
        session.withCookies(token) { store.saveFromResponse(url, cookies) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val site = url.cookieSite() ?: return emptyList()
        val session = sessions.getValue(site)
        val token = inFlight.get()?.getValue(site) ?: session.cookieToken()
        return session.withCookies(token) { store.loadForRequest(url) }.orEmpty()
    }
}

private class BrowserCookies : CookieJar {
    private val manager by lazy { CookieManager.getInstance() }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        for (cookie in cookies) manager.setCookie(url.toString(), cookie.toString())
        manager.flush()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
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
    .apply {
        val cookies = SessionCookies(BrowserCookies())
        cookieJar(cookies)
        addInterceptor(cookies)
    }
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .withSiteHeaders()
    .addInterceptor { chain ->
        val app = context.applicationContext as? HaruApp
        try {
            chain.proceed(chain.request()).also { response ->
                if (response.code >= 400) app?.logEvent(DiagnosticEvent.HTTP_FAILURE, response.code)
                if (response.code == 429 && app != null) {
                    val host = response.request.url.host
                    Site.entries.firstOrNull { it.base.toHttpUrl().host == host }?.let { site ->
                        app.idlePreloader.rateLimited(site, retryAfterMs(response.header("Retry-After")))
                    }
                }
            }
        } catch (failure: IOException) {
            if (!chain.call().isCanceled()) app?.logEvent(DiagnosticEvent.NETWORK_FAILURE)
            throw failure
        }
    }.build()

// Public availability checks must not read, mutate, or replay a browser login.
// Keep the transport settings, but never follow a login/challenge redirect or retry.
internal fun OkHttpClient.publicChecks() = newBuilder()
    .cookieJar(CookieJar.NO_COOKIES)
    .authenticator(okhttp3.Authenticator.NONE)
    .cache(null)
    .followRedirects(false)
    .retryOnConnectionFailure(false)
    .callTimeout(12, TimeUnit.SECONDS)
    .build()

internal class UnrecognizedFeed(site: Site) : IOException("Unrecognized ${site.name} listing")
class VerificationRequired(val url: String) : IOException("Verification required")
class HttpFailure(val status: Int, val retryAfterMs: Long? = null) : IOException("HTTP $status")

internal enum class LoadIssue(val messageId: Int) {
    GENERIC(R.string.feed_failed), VERIFY(R.string.feed_failed),
    RATE_LIMIT(R.string.site_rate_limited),
    SECURE(R.string.feed_secure_error), TIMEOUT(R.string.feed_timeout), UNREACHABLE(R.string.feed_unreachable),
}

internal fun Exception.loadIssue(): LoadIssue = when (this) {
    is VerificationRequired -> LoadIssue.VERIFY
    is HttpFailure -> if (status == 429) LoadIssue.RATE_LIMIT else LoadIssue.GENERIC
    is com.hanestl.flule34.account.AccountError -> when (label) {
        R.string.account_verify -> LoadIssue.VERIFY
        R.string.site_rate_limited -> LoadIssue.RATE_LIMIT
        else -> LoadIssue.GENERIC
    }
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

private const val PAGE_LIMIT_BYTES = 8L * 1024 * 1024

internal class PageResponse(response: Response, maxBytes: Long) {
    constructor(response: Response) : this(response, PAGE_LIMIT_BYTES)

    val code = response.code
    // The last hop may be a login or error endpoint that itself returns 404.
    val route = generateSequence(response) { it.priorResponse }.map { it.request.url }.toList()
    val headers: Headers = response.headers
    val isRedirect = response.isRedirect
    val isSuccessful = response.isSuccessful
    val body: String

    init {
        require(maxBytes in 0L until Long.MAX_VALUE)
        // Bound the decoded stream too: gzip and chunked responses often have no Content-Length.
        // request() stops at the limit or EOF, leaving accepted bytes buffered for BOM-aware string().
        val payload = response.body
        if (payload.contentLength() > maxBytes || payload.source().request(maxBytes + 1)) {
            throw IOException("Response exceeds byte limit")
        }
        body = payload.string()
    }
}

// One exchange only. Keep cancellation wired to the call through the entire body read.
internal suspend fun Call.readPage(maxBytes: Long = PAGE_LIMIT_BYTES): PageResponse = suspendCancellableCoroutine { pending ->
    pending.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { pending.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            val result = try {
                response.use { PageResponse(it, maxBytes) }
            } catch (e: Exception) {
                pending.resumeWithException(e)
                return
            }
            pending.resume(result)
        }
    })
}

internal suspend fun OkHttpClient.getPage(url: HttpUrl, page: Int = 1): String = getPageOrEnd(url, page).orEmpty()

// null means an explicit pagination 404. A blank 200 is still subject to page validation.
internal suspend fun OkHttpClient.getPageOrEnd(url: HttpUrl, page: Int): String? {
    val response = fetchPage(url, page)
    if (response.code == 404 && page > 1) return null
    if (!response.isSuccessful) throw HttpFailure(response.code, retryAfterMs(response.headers["Retry-After"]))
    return response.body
}

internal suspend fun OkHttpClient.fetchPage(url: HttpUrl, page: Int = 1, probe: Boolean = false): PageResponse {
    val request = Request.Builder().url(url)
        .apply { if (probe) header("Cache-Control", "no-cache, no-store") }
        .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8").build()
    var attempt = 0
    while (true) {
        val response = newCall(request).readPage()
        // A rate limit is not a request for verification, even with a challenge-shaped body.
        if (response.code == 429) return response
        if (response.code == 404 && page > 1) return response
        if (response.headers["cf-mitigated"].equals("challenge", true) || isChallenge(response.body)) {
            throw VerificationRequired(url.toString())
        }
        if (response.isSuccessful || probe) return response
        val retry = retryAfterMs(response.headers["Retry-After"])
        if (attempt >= 2 || response.code !in setOf(500, 502, 503, 504) || (retry ?: 0L) > 2000L) {
            return response
        }
        delay(retry ?: (250L shl attempt))
        attempt++
    }
}
