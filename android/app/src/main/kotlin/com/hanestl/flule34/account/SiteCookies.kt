package com.hanestl.flule34.account

import android.webkit.CookieManager
import okhttp3.HttpUrl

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
