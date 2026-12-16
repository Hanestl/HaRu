package com.hanestl.flule34

import androidx.activity.ComponentDialog
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.platform.app.InstrumentationRegistry

// Deliver Back to the dialog hosting this node, independent of system window focus.
internal fun SemanticsNodeInteraction.pressDialogWindowBack() {
    val view = (assertIsDisplayed().fetchSemanticsNode().root as ViewRootForTest).view
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val owner = view.rootView.findViewTreeOnBackPressedDispatcherOwner()
        check(owner is ComponentDialog)
        owner.onBackPressedDispatcher.onBackPressed()
    }
}
