package com.hanestl.flule34.account

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SubscriptionResolutionTest {
    private fun row(page: Int) = CollectionItem("$page", "Item $page", "/members/$page/")

    @Test fun followsLaterPagesAndOnlyRulesOutAbsentAfterEmpty() = runTest {
        val target = row(24).path
        val absent = row(1000).path
        val pages = mutableListOf<Int>()
        val statuses = SubscriptionLookup(setOf(target, absent)).resolve({ true }) { page ->
            pages.add(page)
            if (page > 24) emptyList() else listOf(row(page))
        }
        assertEquals((1..25).toList(), pages)
        assertEquals(mapOf(target to true, absent to false), statuses)
    }

    @Test fun aStalledReadKeepsUnknownAndResumesAtThatPage() = runTest {
        val target = row(2).path
        val lookup = SubscriptionLookup(setOf(target))
        val pages = mutableListOf<Int>()
        assertTrue(lookup.resolve({ true }) { pages.add(it); listOf(row(1)) }.isEmpty())
        assertEquals(true, lookup.resolve({ true }) { pages.add(it); listOf(row(it)) }[target])
        assertEquals(listOf(1, 2, 2), pages)
    }

    @Test fun inactiveViewMakesNoRequestAndUpperLimitNeverInventsAnAnswer() = runTest {
        val target = row(101).path
        val lookup = SubscriptionLookup(setOf(target))
        var requests = 0
        assertTrue(lookup.resolve({ false }) { error("Offscreen request") }.isEmpty())
        assertTrue(lookup.resolve({ true }) { requests++; listOf(row(it)) }.isEmpty())
        assertEquals(100, requests)
        assertEquals(true, lookup.resolve({ true }) { listOf(row(it)) }[target])
    }

    @Test fun transientFailureKeepsItsPageForUserRetry() = runTest {
        val target = row(22).path
        val lookup = SubscriptionLookup(setOf(target))
        val pages = mutableListOf<Int>()
        try {
            lookup.resolve({ true }) { page ->
                if (page == 21) throw IOException("Offline")
                listOf(row(page))
            }
            fail("A failed page is not a negative answer")
        } catch (_: IOException) { }
        assertEquals(true, lookup.resolve({ true }) { pages.add(it); listOf(row(it)) }[target])
        assertEquals(listOf(21, 22), pages)
    }
}
