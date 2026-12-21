package com.hanestl.flule34

import android.content.SharedPreferences

internal const val PRIVATE_MODE = "incognito"
internal const val SAVE_VISITS = "saveLocalVisits"
internal const val SAVE_GUEST_SEARCH = "saveGuestSearchHistory"

// This namespace is local to the store, never a website user or a feed session.
internal val Site.guestSearchKey get() = "local:$id"

internal fun Site.historyOwner(account: String?, guestEnabled: Boolean, privateMode: Boolean): String? = when {
    privateMode -> null
    account != null -> account
    guestEnabled -> guestSearchKey
    else -> null
}

// Check the source account again inside the transaction. Never move an in-flight search
// to another account (or to guest history) when the user signs out.
internal fun SharedPreferences.canSaveSearch(site: Site, expected: String): Boolean {
    val account = site.searchOwner(getString("account_${site.name}_id", null))
    val owner = site.historyOwner(account, getBoolean(SAVE_GUEST_SEARCH, false), getBoolean(PRIVATE_MODE, false))
    return owner == expected && (account == null || getBoolean("saveSearchHistory", true))
}

internal fun SharedPreferences.canRecordVisit() = getBoolean(SAVE_VISITS, false) && !getBoolean(PRIVATE_MODE, false)
