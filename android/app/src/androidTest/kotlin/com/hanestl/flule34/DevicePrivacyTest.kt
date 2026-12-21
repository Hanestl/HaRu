package com.hanestl.flule34

import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import android.database.sqlite.SQLiteDatabase
import com.hanestl.flule34.storage.LocalStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DevicePrivacyTest {
    @Test fun selectedCleanupCountsRealEntriesAndNeverClearsAnotherAccount() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("cleanup-scopes-test", 0)
        val file = File.createTempFile("privacy-test-", ".sqlite", context.cacheDir)
        val accounts = mapOf("account_R34_id" to "42", "account_HANIME_id" to "42")
        val scopes = searchScopes(accounts)
        val chosen = scopes.filter { (it.site == Site.HANIME) == it.guest }.toSet()
        try {
            prefs.edit { clear(); accounts.forEach { (key, value) -> putString(key, value) } }
            LocalStore(context, file.absolutePath).use { store -> runBlocking {
                for (entry in scopes) store.recordSearch("example", entry.owner)
                store.recordSearch("different", "123")
                val video = Video(Site.R34, "42", "Example", "")
                store.recordVisit(video) { true }
                store.record(video, 8000L, 60000L)
                val initial = store.historyCounts(scopes)
                assertEquals(1L, initial.progress)
                assertEquals(1L, initial.visits)
                assertEquals(4L, initial.searches.values.sum())
                prefs.edit { putString("account_R34_id", "123") }
                assertTrue(runCatching { store.clearSelectedSearches(chosen, prefs) }.isFailure)
                assertEquals(initial, store.historyCounts(scopes))
                prefs.edit { putString("account_R34_id", "42") }
                store.clearSelectedSearches(chosen, prefs)
                val current = store.historyCounts(scopes)
                assertEquals(2L, current.searches.values.sum())
                assertTrue(chosen.all { current.searches[it] == 0L })
                assertEquals(listOf("different"), store.searchHistory("123"))
                store.clearVisits()
                assertEquals(current.copy(visits = 0L), store.historyCounts(scopes))
            } }
        } finally {
            prefs.edit { clear() }
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test fun aPendingWriteCannotCrossSignInSignOutOrPrivateBrowsing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("device-privacy-test", 0)
        prefs.edit { clear() }
        try {
            val site = Site.HANIME
            val account = requireNotNull(site.searchOwner("77"))
            val guest = site.guestSearchKey
            assertFalse(prefs.canSaveSearch(site, guest))
            assertFalse(prefs.canRecordVisit())
            prefs.edit { putBoolean(SAVE_GUEST_SEARCH, true); putBoolean(SAVE_VISITS, true) }
            assertTrue(prefs.canSaveSearch(site, guest))
            assertFalse(prefs.canSaveSearch(Site.R34, guest))
            assertTrue(prefs.canRecordVisit())
            prefs.edit { putString("account_HANIME_id", "77") }
            assertFalse(prefs.canSaveSearch(site, guest))
            assertTrue(prefs.canSaveSearch(site, account))
            prefs.edit { putBoolean(PRIVATE_MODE, true) }
            assertFalse(prefs.canRecordVisit())
            assertFalse(prefs.canSaveSearch(site, account))
            assertFalse(prefs.canSaveSearch(Site.R34, Site.R34.guestSearchKey))
            prefs.edit { putBoolean(PRIVATE_MODE, false); putBoolean("saveSearchHistory", false) }
            assertTrue(prefs.canRecordVisit())
            assertFalse(prefs.canSaveSearch(site, account))
            prefs.edit { remove("account_HANIME_id") }
            assertFalse(prefs.canSaveSearch(site, account))
            assertTrue(prefs.canSaveSearch(site, guest))
        } finally {
            prefs.edit { clear() }
        }
    }
}
