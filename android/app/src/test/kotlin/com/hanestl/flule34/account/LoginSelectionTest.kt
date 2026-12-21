package com.hanestl.flule34.account

import org.junit.Assert.*
import org.junit.Test

class LoginSelectionTest {
    @Test fun lateSavedAccountCannotOverwriteANewSelectionOrUserEdit() {
        val first = LoginSecret("one@example.invalid", "first fixture")
        val second = LoginSecret("two@example.invalid", "second fixture")
        val draft = LoginDraft()
        val stale = draft.generation
        draft.clear()
        draft.fill(draft.generation, second, false)
        draft.fill(stale, first, true)
        assertTrue(draft.email == second.email && draft.password == second.password)
        assertTrue(draft.save && !draft.automatic)
        val beforeEdit = draft.generation
        draft.editEmail(first.email)
        draft.fill(beforeEdit, second, true)
        assertTrue(draft.password.isEmpty() && !draft.save && !draft.automatic && !draft.loaded)
    }

    @Test fun accountOnlyAndManuallyEditedPasswordsDoNotCrossOwners() {
        val draft = LoginDraft()
        draft.fill(draft.generation, LoginSecret("one@example.invalid", ""), true)
        assertFalse(draft.save || draft.automatic)
        draft.password = "manual"
        draft.editEmail("two@example.invalid")
        assertTrue(draft.password.isEmpty())
        val request = draft.generation
        draft.clear()
        draft.fill(request, LoginSecret("one@example.invalid", "fixture"), true)
        assertTrue(draft.email.isEmpty() && draft.password.isEmpty() && !draft.automatic)
    }
}
