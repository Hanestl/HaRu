package com.hanestl.flule34

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.account.OfficialPageHeader
import com.hanestl.flule34.network.HanimePage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test

class StartupVerificationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val gate = StartupGate()
    private val active = IdleWindow(true, true)
    private val window = MutableStateFlow(IdleWindow())
    private var checks = 0
    private var verified = 0
    private var enabled by mutableStateOf(true)
    private var revision by mutableIntStateOf(0)

    private fun host(result: suspend () -> HanimePage?) {
        ui.setContent {
            val label = "check $revision"
            StartupCheck(gate, window, enabled, { checks++; result() }, { verified++ }) { page, close, done ->
                TextButton(onClick = if (page == HanimePage.HOME) close else done) { Text(label) }
            }
        }
    }

    @Test fun onlyWhenFocusedAndDismissalSurvivesRecompositionAndResume() {
        host { HanimePage.HOME }
        ui.runOnIdle { window.value = IdleWindow(true, false) }
        ui.runOnIdle { check(checks == 0); window.value = active }
        ui.waitUntil(3_000) { gate.page != null }
        ui.runOnIdle { revision++ }
        ui.onNodeWithText("check 1").performClick()
        ui.runOnIdle { window.value = IdleWindow() }
        ui.runOnIdle { window.value = active; revision++ }
        ui.onNodeWithText("check 2").assertDoesNotExist()
        ui.runOnIdle { check(checks == 1 && verified == 0 && gate.page == null) }
    }

    @Test fun verificationRefreshesOnlyOnce() {
        window.value = active
        host { HanimePage.LOGIN }
        ui.waitUntil(3_000) { gate.page != null }
        ui.onNodeWithText("check 0").performClick()
        ui.runOnIdle { check(checks == 1 && verified == 1 && gate.page == null) }
    }

    @Test fun manualLoginWinsOverALateCheck() {
        val result = CompletableDeferred<HanimePage>()
        window.value = active
        host { result.await() }
        ui.waitUntil(3_000) { checks == 1 }
        ui.runOnIdle { gate.dismiss(); result.complete(HanimePage.LOGIN) }
        ui.onNodeWithText("check 0").assertDoesNotExist()
        ui.runOnIdle { check(checks == 1 && verified == 0 && gate.page == null) }
    }

    @Test fun regionHintIsLimitedToHanimeVerification() {
        var site by mutableStateOf(Site.HANIME)
        var login by mutableStateOf(false)
        val hint = ui.activity.getString(R.string.hanime_verification_region)
        ui.setContent {
            Column(Modifier.width(320.dp)) {
                OfficialPageHeader(site, login, "example.invalid", false, 100, {}, {}, {})
            }
        }
        ui.onNodeWithText(hint).assertIsDisplayed()
        ui.runOnIdle { login = true }
        ui.onNodeWithText(hint).assertDoesNotExist()
        ui.runOnIdle { login = false; site = Site.R34 }
        ui.onNodeWithText(hint).assertDoesNotExist()
    }

    @Test fun privateLaunchSkipsTheProbeEvenAfterTurningPrivacyOff() {
        enabled = false
        window.value = active
        host { error("unexpected request") }
        ui.runOnIdle { enabled = true }
        ui.runOnIdle { check(gate.consumed && checks == 0) }
    }
}
