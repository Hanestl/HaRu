package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import com.hanestl.flule34.network.HanimePage
import com.hanestl.flule34.network.PageResponse
import com.hanestl.flule34.network.startupChallengePage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import java.io.IOException

// The logout endpoint is a mutation. Never follow an arbitrary redirect, resubmit it,
// or require an additional home load after we have already seen a signed-out response.
internal suspend fun confirmHanimeLogout(fetch: suspend (String) -> PageResponse): Boolean {
    val home = Site.HANIME.base.toHttpUrl()
    for (path in listOf("/logout", "/")) {
        currentCoroutineContext().ensureActive()
        val requested = home.resolve(path) ?: return false
        val response = try { fetch(path) } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            return false
        }
        currentCoroutineContext().ensureActive()
        if (response.route.singleOrNull() != requested ||
            response.headers["cf-mitigated"].equals("challenge", true) ||
            startupChallengePage(response.body, HanimePage.HOME)) return false
        if (response.code == 401) return true
        if (response.isRedirect) {
            val target = requested.resolve(response.headers["Location"] ?: return false) ?: return false
            if (target.isHanimeLogin()) return true
            if (target.scheme != home.scheme || target.host != home.host || target.port != home.port ||
                target.username.isNotEmpty() || target.password.isNotEmpty() ||
                target.encodedPath.trimEnd('/') == "/logout") return false
            // Ignore the redirect destination. Check only the canonical home page.
            continue
        }
        if (!response.isSuccessful) return false
        val doc = Jsoup.parse(response.body, requested.toString())
        if (doc.selectFirst("#user-modal-trigger[href*=/user/]") != null) continue
        var login = false
        var logout = false
        for (element in doc.select("a[href], form[action]")) {
            val attribute = if (element.tagName() == "a") "href" else "action"
            val link = element.absUrl(attribute).toHttpUrlOrNull() ?: continue
            if (link.isHanimeLogin()) login = true
            if (link.host == home.host && link.encodedPath.trimEnd('/') == "/logout") {
                logout = true
                break
            }
        }
        if (login && !logout) return true
    }
    return false
}

internal suspend fun AccountSession.hanimeLogout(
    owner: () -> String?, expectedOwner: String, pending: AccountSession.Token?, localOnly: Boolean,
    disableRecovery: () -> Unit, remote: suspend (AccountSession.Token) -> Boolean,
    clear: (AccountSession.Token) -> Unit,
): AccountSession.Token? {
    require(!localOnly || pending != null)
    return transition(owner, pending) { token ->
        if (token.owner != expectedOwner) rejected()
        disableRecovery()
        val confirmed = localOnly || remote(token)
        currentCoroutineContext().ensureActive()
        if (!confirmed) return@transition pendingLogout(token, owner)
        check(token, owner)
        clear(token)
        null
    }
}
