package com.hanestl.flule34.account

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SubscriptionActivityCacheTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("test_subscription_activity", Context.MODE_PRIVATE)
    private var user: String? = "synthetic-account"
    private fun cache() = SubscriptionActivityCache(prefs) { user }
    private val stamps = mapOf("/members/1/" to SubscriptionStamp(1000, 900), "other" to SubscriptionStamp(1000, null))
    private val ids = stamps.keys.toList()

    @After fun cleanup() { prefs.edit().clear().commit() }

    @Test fun reopeningKeepsUnknownDatesButDoesNotExtendExpiry() = runBlocking {
        cache().open()!!.write(stamps, now = 1000)
        val reopened = cache().open()!!
        assertEquals(stamps, reopened.read(ids, 1299))
        assertTrue(reopened.read(ids, 1300).isEmpty())
        assertTrue(reopened.read(ids, 999).isEmpty())
        assertTrue(prefs.all.keys.none { it.contains("synthetic-account") || it.contains("members") })
    }

    @Test fun lateBatchCannotReplaceANewerScan() = runBlocking {
        val late = cache().open()!!
        val newer = mapOf("other" to SubscriptionStamp(1100, 1050))
        cache().open()!!.write(newer, now = 1100)
        late.write(stamps, now = 1150)
        assertEquals(stamps + newer, cache().open()!!.read(ids, 1150))
    }

    @Test fun rollbackReplacesFutureChecksAndExpiredBatchesStayDeleted() = runBlocking {
        val session = cache().open()!!
        session.write(stamps, now = 1000)
        val corrected = mapOf("other" to SubscriptionStamp(950, 910))
        session.write(corrected, now = 950)
        session.write(stamps, now = 951)
        assertEquals(corrected, session.read(ids, 1000))
        session.write(corrected, now = 1250)
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun changedOwnerAndRevokedScansCannotRepublish() = runBlocking {
        val original = cache().open()!!
        original.write(stamps, now = 1000)
        user = "second-account"
        assertTrue(cache().open()!!.read(ids, 1001).isEmpty())
        assertTrue(original.read(ids, 1001).isEmpty())
        user = null
        assertNull(cache().open())
        cache().invalidate()
        user = "synthetic-account"
        original.write(stamps, now = 1001)
        assertTrue(cache().open()!!.read(ids, 1001).isEmpty())
    }
}
