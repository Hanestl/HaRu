package com.hanestl.flule34

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyOwnerTest {
    @Test fun historyPromptTracksOnlyItsOwnSiteEvenWhenIdsOverlap() {
        for (site in Site.entries) {
            val prompt = SearchScope(site, requireNotNull(site.searchOwner("42")))
            val key = "account_${site.name}_id"
            val other = Site.entries.single { it != site }
            val otherKey = "account_${other.name}_id"
            val both = mapOf(key to "42", otherKey to "42")
            assertTrue(prompt.matchesAccount(both))
            assertTrue(prompt.matchesAccount(both + (otherKey to "99")))
            assertTrue(prompt.matchesAccount(both - otherKey))
            assertFalse(prompt.matchesAccount(both + (key to "99")))
            assertFalse(prompt.matchesAccount(both - key))
            assertFalse(prompt.matchesAccount(both + (key to "")))
        }
    }

    @Test fun siteNamespaceAndInvalidValuesCannotConfirmAnotherHistory() {
        val accounts = mapOf("account_HANIME_id" to "42", "account_R34_id" to "42")
        assertFalse(SearchScope(Site.HANIME, "42").matchesAccount(accounts))
        assertFalse(SearchScope(Site.R34, "hanime1:42").matchesAccount(accounts))
        val prompt = SearchScope(Site.R34, "42")
        assertFalse(prompt.matchesAccount(mapOf("account_R34_id" to 42)))
        assertFalse(prompt.matchesAccount(mapOf("account_R34_id" to "42x")))
    }

    @Test fun searchPoliciesAreBackwardCompatibleAndKeepIndependentNamespaces() {
        assertEquals(SearchPolicy.SIGNED_IN, SearchPolicy.read(emptyMap<String, Any>()))
        for (policy in SearchPolicy.entries) {
            assertEquals(policy, SearchPolicy.read(mapOf(
                "saveSearchHistory" to policy.account, SAVE_GUEST_SEARCH to policy.guest,
            )))
        }
        val old = searchScopes(mapOf("account_R34_id" to "42", "account_HANIME_id" to "42"))
        assertEquals(4, old.map { it.owner }.distinct().size)
        val guests = searchScopes(emptyMap<String, Any>())
        assertEquals(guests, old.filter { it.guest })
        assertTrue(guests.all { it.matchesAccount(mapOf("account_R34_id" to "43")) })
    }
}
