package com.hanestl.flule34

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyOwnerTest {
    @Test fun historyPromptTracksOnlyItsOwnSiteEvenWhenIdsOverlap() {
        for (site in Site.entries) {
            val prompt = PrivacyAction.Search(site, requireNotNull(site.searchOwner("42")))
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
        assertFalse(PrivacyAction.Search(Site.HANIME, "42").matchesAccount(accounts))
        assertFalse(PrivacyAction.Search(Site.R34, "hanime1:42").matchesAccount(accounts))
        val prompt = PrivacyAction.Search(Site.R34, "42")
        assertFalse(prompt.matchesAccount(mapOf("account_R34_id" to 42)))
        assertFalse(prompt.matchesAccount(mapOf("account_R34_id" to "42x")))
    }
}
