package com.hanestl.flule34.account

import com.hanestl.flule34.Site

// Shared by all AccountApi instances for one site. Identity, not the user ID, distinguishes
// successive logins. Hold the monitor only for local state transitions, never for HTTP.
internal class AccountSession {
    class Token(val owner: String?)
    private var current = Token(null)
    private var changing = false

    @Synchronized fun capture(owner: () -> String?): Token {
        if (changing) rejected()
        val id = owner()
        if (current.owner != id) current = Token(id)
        return current
    }

    @Synchronized fun check(expected: Token, owner: () -> String?) {
        if (expected !== current || expected.owner != owner()) rejected()
    }

    // Carry an unconfirmed sign-out across the prompt. A new login (even for the same
    // owner) or any intervening transition invalidates both retry and local confirmation.
    @Synchronized fun pendingLogout(expected: Token, owner: () -> String?): Token {
        check(expected, owner)
        current = Token(expected.owner)
        return current
    }

    // Publish identity and invalidate account-scoped caches under the same generation check.
    @Synchronized fun publish(expected: Token, owner: () -> String?, id: String?, renew: Boolean = false,
                              update: () -> Unit) {
        check(expected, owner)
        if (!renew && expected.owner == id) return
        update()
        current = Token(id)
    }

    // Retire old reads as soon as login/logout starts. A concurrent transition must not be
    // queued for a different owner; the caller can explicitly try again after completion.
    suspend fun <T> transition(owner: () -> String?, expected: Token? = null, block: suspend (Token) -> T): T {
        val token = synchronized(this) {
            if (changing) rejected()
            if (expected != null) check(expected, owner)
            current = Token(owner())
            changing = true
            current
        }
        try {
            return block(token)
        } finally {
            synchronized(this) {
                if (current === token) current = Token(token.owner)
                changing = false
            }
        }
    }
}

internal val accountSessions = Site.entries.associateWith { AccountSession() }
