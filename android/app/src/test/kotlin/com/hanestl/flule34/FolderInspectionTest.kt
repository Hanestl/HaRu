package com.hanestl.flule34

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class FolderInspectionTest {
    private val a = Video(Site.R34, "42", "A", "")
    private val b = Video(Site.HANIME, "42", "B", "")

    @Test fun cleanupOnlyTargetsConfirmedFolderMembersAcrossSites() {
        val members = listOf(a, b, a.copy(title = "old"))
        val invalid = setOf("42", "77")
        assertEquals(listOf(a), invalidInFolder(members, invalid))
        assertEquals(listOf(b), invalidInFolder(members, setOf("hanime1:42")))
        assertTrue(invalidInFolder(emptyList(), invalid).isEmpty())
    }

    @Test fun aRecheckCanOnlyShrinkTheSelection() {
        val confirmed = invalidInFolder(listOf(a, b), setOf("42"))
        val updated = invalidInFolder(confirmed, setOf("hanime1:42"))
        assertTrue(updated.isEmpty())
    }

    @Test fun stopOnPersistentNetworkFailureInsteadOfRequestingEveryPage() = runTest {
        val updates = mutableListOf<Inspection>()
        val result = inspectFolder(List(500) { a.copy(id = it.toString()) },
            { throw IOException("offline") }, { updates += it })
        assertEquals(Inspection(3, 3, true), result)
        assertEquals(listOf(1, 2, 3), updates.map { it.checked })
    }

    @Test fun inconclusiveResultsDoNotCountAsRemovedAndSuccessResetsFailureStreak() = runTest {
        val updates = mutableListOf<Inspection>()
        val result = inspectFolder(listOf(a, a, b, a, b), { it == b }, { updates += it })
        assertEquals(Inspection(5, 3), result)
        assertEquals(result, updates.last())
    }

    @Test fun cancellationIsNeverConvertedIntoAnInvalidVideo() = runTest {
        var count = 0
        try {
            inspectFolder(listOf(a, b), { count++; throw CancellationException() }, { fail() })
            fail("Inspection should stop immediately")
        } catch (_: CancellationException) { assertEquals(1, count) }
    }
}
