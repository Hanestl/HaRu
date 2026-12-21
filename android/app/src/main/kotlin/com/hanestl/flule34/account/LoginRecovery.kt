package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

// A foreground check can race an expiry reported by a shelf as well as another activity.
// Only one worker may run per site. Explicit user actions always take precedence.
internal class LoginGate {
    private val exclusive = Mutex()
    private var worker: Job? = null
    private var pendingActions = 0
    private var forms = 0
    val expired = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Synchronized fun openForm() {
        forms++
        worker?.cancel()
    }

    @Synchronized fun closeForm() { forms-- }

    suspend fun <T> manual(action: suspend () -> T): T {
        synchronized(this) {
            pendingActions++
            worker?.cancel()
        }
        try {
            return exclusive.withLock { action() }
        } finally {
            synchronized(this) { pendingActions-- }
        }
    }

    // A manual sign-out cancels and drains recovery before retiring outstanding site reads.
    // No suspending work between disabling recovery and clearing the local session.
    suspend fun logout(sessions: AccountSession, owner: () -> String?, expectedOwner: String,
                       disableRecovery: () -> Unit, clearSession: (AccountSession.Token) -> Unit) = manual {
        sessions.transition(owner) { token ->
            if (token.owner != expectedOwner) rejected()
            disableRecovery()
            // A cookie response cannot slip in between deletion and publishing the new generation.
            sessions.withCookies(token) {
                sessions.check(token, owner)
                clearSession(token)
            } ?: rejected()
        }
    }

    suspend fun recover(action: suspend () -> Unit) {
        if (!exclusive.tryLock()) return
        try {
            coroutineScope {
                synchronized(this@LoginGate) {
                    if (forms > 0 || pendingActions > 0) return@coroutineScope
                    worker = coroutineContext.job
                }
                action()
            }
        } catch (_: CancellationException) {
            // A user action only cancels this check, not the lifecycle observer.
            kotlin.coroutines.coroutineContext.ensureActive()
        } finally {
            synchronized(this) { worker = null }
            exclusive.unlock()
        }
    }

    // Serialize the final cancellation check and publication with openForm/manual.
    @Synchronized fun publish(action: () -> Unit) {
        checkNotNull(worker).ensureActive()
        action()
    }
}

internal val loginGates = Site.entries.associateWith { LoginGate() }

// Persisted across process death. Do not repeatedly displace a browser on single-session sites.
internal fun mayRecover(last: Long, now: Long) = last == 0L || now - last >= 15 * 60_000L

// A failed, cancelled or wrong-owner recovery must not install a login in the shared WebView.
// Read the current cookie jar but stage Set-Cookie locally until the identity is confirmed.
internal class RecoveryCookies(private val original: CookieJar) : CookieJar {
    private val received = mutableListOf<Pair<HttpUrl, List<Cookie>>>()

    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        received.add(url to cookies)
    }

    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val staged = received.flatMap { it.second }.filter { it.matches(url) }.associateBy { it.name }
        return original.loadForRequest(url).filterNot { it.name in staged } +
            staged.values.filter { it.expiresAt > System.currentTimeMillis() }
    }

    @Synchronized fun publish() {
        received.forEach { (url, cookies) -> original.saveFromResponse(url, cookies) }
        received.clear()
    }
}
