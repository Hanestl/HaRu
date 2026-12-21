package com.hanestl.flule34

import org.junit.Assert.*
import org.junit.Test

class LocalPrivacyTest {
    @Test fun guestNamespaceIsPerSiteAndCannotBecomeAnAccount() {
        assertNotEquals(Site.R34.guestSearchKey, Site.HANIME.guestSearchKey)
        for (site in Site.entries) {
            val key = site.guestSearchKey
            assertNull(site.historyOwner(null, guestEnabled = false, privateMode = false))
            assertEquals(key, site.historyOwner(null, guestEnabled = true, privateMode = false))
            assertTrue(Site.entries.all { it.searchOwner(key) == null })
            val account = requireNotNull(site.searchOwner("42"))
            for (guest in listOf(false, true)) {
                assertEquals(account, site.historyOwner(account, guest, privateMode = false))
                assertNull(site.historyOwner(account, guest, privateMode = true))
                assertNull(site.historyOwner(null, guest, privateMode = true))
            }
        }
    }

    @Test fun settingsListenForPrivacyChangesWithoutExposingAccountSecrets() {
        val privacy = UiSettings.section(SettingsGroup.Privacy)
        assertTrue(privacy.flags.containsAll(setOf(SAVE_VISITS, SAVE_GUEST_SEARCH, PRIVATE_MODE)))
        assertTrue(UiSettings.feed.flags.containsAll(setOf(SAVE_GUEST_SEARCH, PRIVATE_MODE)))
        assertFalse(UiSettings.feed.keys.contains(SAVE_VISITS))
        assertFalse(UiSettings.root.keys.contains(SAVE_GUEST_SEARCH))
    }
}
