package com.hanestl.flule34.account

import android.webkit.CookieManager
import okhttp3.HttpUrl

// Limit cleanup to this site. Never use removeAllCookies or clear the shared WebView store.
internal fun clearSiteCookies(origin: HttpUrl) {
    require(origin.isHttps && origin.encodedPath == "/")
    val manager = CookieManager.getInstance()
    // Both official login pages allow the apex and www host. Clear root cookies first so
    // each subsequent lookup only needs to expire cookies scoped to the login route.
    for (host in listOf(origin.host, "www.${origin.host}")) {
        for (path in listOf("/", "/login", "/login/")) {
            val url = origin.newBuilder().host(host).encodedPath(path).build().toString()
            val names = manager.getCookie(url).orEmpty().split(';')
                .map { it.substringBefore('=').trim() }
                .filter { it.isNotEmpty() && it.all { ch -> ch.code in 33..126 && ch != ';' } }
                .distinct()
            for (name in names) {
                val expiry = "$name=; Max-Age=0; Path=$path; Secure; HttpOnly"
                manager.setCookie(url, expiry)
                if (!name.startsWith("__Host-")) manager.setCookie(url, "$expiry; Domain=$host")
            }
        }
    }
    manager.flush()
}
