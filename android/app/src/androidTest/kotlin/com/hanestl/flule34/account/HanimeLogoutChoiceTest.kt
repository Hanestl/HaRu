package com.hanestl.flule34.account

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.hanestl.flule34.HanimeLogoutChoice
import com.hanestl.flule34.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HanimeLogoutChoiceTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun localAndRetryAndDismissAreSeparateExplicitChoices() {
        val calls = mutableListOf<String>()
        ui.setContent {
            MaterialTheme {
                HanimeLogoutChoice({ calls += "cancel" }, { calls += "retry" }, { calls += "local" })
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.hanime_logout_explanation)).assertIsDisplayed()
        ui.runOnIdle { check(calls.isEmpty()) }
        ui.onNodeWithText(ui.activity.getString(R.string.account_retry)).performClick()
        ui.runOnIdle { assertEquals(listOf("retry"), calls) }
        ui.onNodeWithText(ui.activity.getString(R.string.hanime_logout_device)).performClick()
        ui.onNodeWithText(ui.activity.getString(android.R.string.cancel)).performClick()
        ui.runOnIdle { assertEquals(listOf("retry", "local", "cancel"), calls) }
    }
}
