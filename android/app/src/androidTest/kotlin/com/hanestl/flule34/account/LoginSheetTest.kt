package com.hanestl.flule34.account

import android.os.Build
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import org.junit.Rule
import org.junit.Test

class LoginSheetTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = context.getString(id)

    private fun assertAutofillExcluded(view: View) {
        if (Build.VERSION.SDK_INT < 26) return
        ui.runOnIdle {
            check(view.isAttachedToWindow)
            check(view.rootView.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS)
            // This Android API accounts for excluded ancestors, unlike the raw child flag.
            check(!view.isImportantForAutofill) { "${view.javaClass.simpleName} is eligible for autofill" }
        }
    }

    @Test fun ruleFormValidatesBeforeNetworkAndTogglesVisibility() {
        val empty = LoginVault(context, Site.R34, "fixture.login.empty")
        ui.setContent {
            MaterialTheme { LoginSheet(Site.R34, { error("unexpected dismissal") }, { error("unexpected login") }, empty) }
        }
        ui.onNodeWithTag("signin-R34").assertIsDisplayed()
        ui.onNodeWithText(label(R.string.signin_form_forgot)).assertExists()
        ui.onNodeWithText(label(R.string.account_verify)).assertDoesNotExist()
        ui.onNodeWithContentDescription(label(R.string.signin_form_show)).performClick()
        ui.onNodeWithContentDescription(label(R.string.signin_form_hide)).performClick()
        ui.onNodeWithTag("signin-submit").performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.signin_form_need_email)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_need_password)).assertExists()
        val node = ui.onNodeWithTag("signin-password").fetchSemanticsNode()
        assertAutofillExcluded((node.root as androidx.compose.ui.platform.ViewRootForTest).view)
    }

    @Test fun hanimeOpensOnlyOfficialPageAndDismissesWithoutAnUnderlyingSheet() {
        val open = mutableStateOf(true)
        lateinit var dialog: View
        ui.setContent {
            CompositionLocalProvider(LocalLoginWebContent provides { url ->
                dialog = LocalView.current
                Text(url)
            }) {
                MaterialTheme {
                    if (open.value) LoginDialog(Site.HANIME, { open.value = false }, { error("unexpected login") })
                }
            }
        }
        ui.onNodeWithTag("signin-HANIME").assertIsDisplayed()
        ui.onNodeWithText(Site.HANIME.base + "/login").assertIsDisplayed()
        ui.onNodeWithText(label(R.string.websignin_hint)).assertExists()
        ui.onNodeWithTag("signin-email").assertDoesNotExist()
        ui.onNodeWithTag("signin-password").assertDoesNotExist()
        ui.onNodeWithTag("signin-submit").assertDoesNotExist()
        ui.onNodeWithText(label(R.string.login_privacy_remember)).assertDoesNotExist()
        assertAutofillExcluded(dialog)
        ui.onNodeWithContentDescription(label(R.string.account_close)).performClick()
        ui.onNodeWithTag("signin-HANIME").assertDoesNotExist()
        ui.onNodeWithTag("signin-password").assertDoesNotExist()
        ui.runOnIdle { check(!open.value) }
    }

    @Test fun legacyCleanupRequiresConfirmationThenDisappears() {
        val namespace = "fixture.login.legacy.${java.util.UUID.randomUUID()}"
        val vault = LoginVault(context, Site.HANIME, namespace)
        val action = label(R.string.websignin_clear_legacy)
        try {
            check(vault.prefs.edit().putString("sealed", "unreadable fixture").commit())
            ui.setContent { MaterialTheme { LegacyLoginCleanup(vault) } }
            ui.waitUntil(5_000) { ui.onAllNodesWithText(action).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(action).performClick()
            ui.onNodeWithText(label(R.string.websignin_clear_note)).assertExists()
            ui.onNodeWithText(label(android.R.string.cancel)).performClick()
            check(vault.hasLegacyLogins)
            ui.onNodeWithText(action).performClick()
            ui.onNodeWithText(label(R.string.feed_clear_all)).performClick()
            ui.waitUntil(5_000) { ui.onAllNodesWithText(action).fetchSemanticsNodes().isEmpty() }
            check(!vault.hasLegacyLogins)
        } finally {
            context.deleteSharedPreferences("$namespace.${Site.HANIME.id}")
        }
    }
}
