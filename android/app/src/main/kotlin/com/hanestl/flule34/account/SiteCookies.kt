package com.hanestl.flule34.account

import android.webkit.CookieManager
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import org.jsoup.Jsoup

internal suspend fun logoutSite(site: Site, request: suspend (String) -> String, clear: () -> Unit) {
    try {
        request(if (site == Site.HANIME) "/logout" else "/logout/")
        // A read-only check: profile() would publish an account change before cookie cleanup.
        val home = request("/")
        if (home.isBlank() || AccountParser.profile(site, Jsoup.parse(home, site.base)) != null) rejected()
    } catch (error: AccountError) {
        // A redirect to login or an expired session on either request already confirms sign-out.
        if (error.label != R.string.account_required) throw error
    }
    currentCoroutineContext().ensureActive()
    clear()
}

// Called only after the site has confirmed logout. Never clear the other site’s WebView session.
internal fun clearSiteCookies(origin: HttpUrl) {
    require(origin.isHttps && origin.encodedPath == "/")
    val manager = CookieManager.getInstance()
    val url = origin.toString()
    val names = manager.getCookie(url).orEmpty().split(';')
        .map { it.substringBefore('=').trim() }
        .filter { it.isNotEmpty() && it.all { ch -> ch.code in 33..126 && ch != ';' } }
        .distinct()
    for (name in names) {
        val expiry = "$name=; Max-Age=0; Path=/; Secure; HttpOnly"
        manager.setCookie(url, expiry)
        if (!name.startsWith("__Host-")) manager.setCookie(url, "$expiry; Domain=${origin.host}")
    }
    manager.flush()
}
