package com.hanestl.flule34.network

import com.hanestl.flule34.Site
import com.hanestl.flule34.Video
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document

private val siteId = Regex("[1-9][0-9]*")

// A stale slug may be canonicalized; a different video, origin or route is never evidence.
internal fun Video.matchesDetail(url: HttpUrl): Boolean {
    val origin = site.base.toHttpUrl()
    if (url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || !siteId.matches(id)) return false
    if (site == Site.HANIME) return url.encodedPath == "/watch" && url.querySize == 1 && url.queryParameter("v") == id
    if (url.query != null || !url.encodedPath.startsWith("/video/$id/")) return false
    val tail = url.pathSegments.drop(2).dropLastWhile { it.isEmpty() }
    return !url.encodedPath.contains("//") &&
        (tail.isEmpty() || (tail.size == 1 && tail.first().none { it in "/\\?#%" || it.isISOControl() }))
}

internal fun Video.trustedDetail(url: HttpUrl, response: PageResponse, doc: Document): Boolean {
    if (!matchesDetail(url) || !response.route.all { matchesDetail(it) }) return false
    for (canonical in doc.select("head link[rel=canonical][href], head meta[property=og:url][content]")) {
        val href = canonical.attr(if (canonical.tagName() == "link") "href" else "content")
        if (!matchesDetail(url.resolve(href) ?: return false)) return false
    }
    return true
}

private val ambiguousError = Regex(
    "log[ -]?in|sign[ -]?in|password|captcha|challenge|cloudflare|access denied|forbidden|private video|" +
        "restricted|too many requests|rate limit|temporar|maintenance|not available in|members only|" +
        "登入|登录|驗證|验证|權限|权限|維護|维护|稍後再試|稍后再试|僅限會員|仅限会员",
    RegexOption.IGNORE_CASE,
)

// No media, unrecognized HTML, player failures or words in comments are not removal signals.
internal fun Video.confirmedMissing(response: PageResponse, doc: Document): Boolean {
    if (response.code != 404 && response.code != 410) return false
    if (response.headers["Retry-After"] != null || response.headers["WWW-Authenticate"] != null ||
        response.headers["Refresh"] != null || response.headers["Location"] != null) return false
    // Downloads and old routes can synthesize these R34V URLs. A 404 there proves nothing.
    if (site == Site.R34) {
        val slug = response.route.first().pathSegments.getOrNull(2)
        if (slug.isNullOrBlank() || slug == "video" || slug == id) return false
    }
    if (doc.selectFirst("meta[http-equiv=refresh], form:has(input[type=password]), video[src], video source[src]") != null) return false
    return !ambiguousError.containsMatchIn(doc.text())
}
