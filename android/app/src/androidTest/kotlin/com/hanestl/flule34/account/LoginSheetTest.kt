package com.hanestl.flule34.account

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import org.junit.Rule
import org.junit.Test

class LoginSheetTest {
    @get:Rule val ui = createComposeRule()

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun show(site: Site) {
        ui.setContent {
            MaterialTheme { LoginDialog(site, { error("unexpected dismissal") }, { error("unexpected login") }) }
        }
        ui.onNodeWithTag("signin-${site.name}").assertIsDisplayed()
    }

    @Test fun ruleFormValidatesBeforeNetworkAndTogglesVisibility() {
        show(Site.R34)
        ui.onNodeWithText(label(R.string.signin_form_forgot)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_web)).assertDoesNotExist()
        ui.onNodeWithContentDescription(label(R.string.signin_form_show)).performClick()
        ui.onNodeWithContentDescription(label(R.string.signin_form_hide)).performClick()
        ui.onNodeWithText(label(R.string.account_login)).performClick()
        ui.onNodeWithText(label(R.string.signin_form_need_email)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_need_password)).assertExists()
    }

    @Test fun hanimeShowsNativeFieldsAndValidatesLocallyAlongsideOfficialLogin() {
        show(Site.HANIME)
        ui.onNodeWithTag("signin-email").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithTag("signin-password").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithTag("signin-submit").performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.signin_form_need_email)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_need_password)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_web)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_register)).assertExists()
        ui.onNodeWithText(label(R.string.signin_form_forgot)).assertDoesNotExist()
    }
}
