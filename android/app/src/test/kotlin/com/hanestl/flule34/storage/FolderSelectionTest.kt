package com.hanestl.flule34.storage

import org.junit.Assert.*
import org.junit.Test

class FolderSelectionTest {
    private val folders = listOf(
        LocalLibrary(1L, "Default", 2),
        LocalLibrary(9L, "Standard", 0, isDefault = true),
        LocalLibrary(7L, "Curated (Preloaded)", 10),
    )

    @Test fun firstSavePreselectsByIdentityNotPositionOrName() {
        val selection = initialSelection(folders, emptySet())
        assertEquals(setOf(9L), selection.added)
        assertTrue(selection.removed.isEmpty())
        assertTrue(selection.toggle(9L).selected.isEmpty())
    }

    @Test fun existingPresetCountsAsFavoriteWithoutAlsoSelectingDefault() {
        val selection = initialSelection(folders, setOf(7L))
        assertEquals(setOf(7L), selection.selected)
        assertTrue(selection.added.isEmpty())
        assertEquals(setOf(7L), selection.toggle(7L).removed)
    }

    @Test fun simultaneousMembershipChangesAreDisjointAndUndoIsAnEmptyDelta() {
        val original = initialSelection(folders, setOf(1L, 7L))
        val edited = original.toggle(9L).toggle(1L)
        assertEquals(setOf(7L, 9L), edited.selected)
        assertEquals(setOf(9L), edited.added)
        assertEquals(setOf(1L), edited.removed)
        assertEquals(original, edited.toggle(1L).toggle(9L))
        assertEquals(setOf(1L, 7L), original.selected)
    }

    @Test fun noImplicitSelectionWhenDefaultIsExcludedFromBulkDestinations() {
        val selection = initialSelection(folders.filterNot { it.isDefault }, emptySet())
        assertTrue(selection.selected.isEmpty())
        assertEquals(setOf(1L), selection.toggle(1L).added)
    }
}
