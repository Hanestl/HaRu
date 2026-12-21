package com.hanestl.flule34.account

import android.content.Context
import android.os.Process
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import java.security.KeyStore
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

// Dedicated encrypted preferences and KeyStore alias. Never open the user’s actual vault.
private class LoginFixture(val name: String) {
    val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val ns = "fixture.login.$name"
    fun open(site: Site = Site.R34) = LoginVault(app, site, ns)
    fun first() = LoginSecret("one@example.invalid", "first fixture")
    fun second() = LoginSecret("two@example.invalid", "second fixture")
    fun reset() {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        for (site in Site.entries) {
            val alias = "$ns.${site.id}"
            app.deleteSharedPreferences(alias)
            if (keys.containsAlias(alias)) keys.deleteEntry(alias)
        }
    }
}

class LoginAccountsTest {
    @get:Rule val ui = createComposeRule()
    private val fixture = LoginFixture(java.util.UUID.randomUUID().toString())
    @After fun cleanup() { fixture.reset() }

    @Test fun corruptLegacyRecordIsRemovableAndDoesNotBlockAnotherAccount() {
        val vault = fixture.open()
        check(vault.prefs.edit().putString("owner", "10").putString("sealed", "invalid")
            .putBoolean("automatic", true).commit())
        val broken = vault.accounts().single()
        check(broken.email.isBlank() && !broken.remembered && !vault.automatic)
        vault.save("20", fixture.second(), true)
        vault.remove(broken.owner)
        check(vault.accounts().single().owner == "20" && vault.automatic)
        check(vault.read("20").password == fixture.second().password)
    }

    @Test fun logoutKeepsSelectedPasswordAndIsolatesOtherOwnersAndSites() {
        val vault = fixture.open()
        vault.save("10", fixture.first(), true)
        vault.save("20", fixture.second(), true)
        val other = fixture.open(Site.HANIME)
        // A legacy record must remain untouched but can no longer enable form recovery.
        check(other.prefs.edit().putString("owner", "10").putString("sealed", "legacy")
            .putBoolean("automatic", true).commit())
        val legacy = other.prefs.all
        check(other.hasLegacyLogins && !vault.hasLegacyLogins)
        check(runCatching { vault.clearLegacyLogins() }.isFailure)
        check(runCatching { other.accounts() }.isFailure && runCatching { other.read("10") }.isFailure)
        check(!other.automatic && runCatching { other.setAutomatic(true) }.isFailure)
        check(runCatching { other.save("10", fixture.second(), true) }.isFailure)
        vault.setAutomatic(false)
        val reopened = fixture.open()
        check(!reopened.automatic && reopened.savedOwner == "20")
        check(reopened.read("20").password == fixture.second().password)
        check(reopened.accounts().map { it.owner } == listOf("20", "10"))
        check(reopened.prefs.all.values.none { it.toString().contains("@example.invalid") || it.toString().contains("fixture") })
        reopened.forgetPassword("10")
        check(reopened.read("10").email == fixture.first().email && reopened.read("10").password.isEmpty())
        check(other.prefs.all == legacy)
        other.setAutomatic(false)
        check(!other.prefs.getBoolean("automatic", true) && other.prefs.getString("sealed", null) == "legacy")
        other.clearLegacyLogins()
        check(!fixture.open(Site.HANIME).hasLegacyLogins && other.savedOwner == null)
        check(reopened.read("20").password == fixture.second().password)
        reopened.remove("20")
        check(reopened.savedOwner == "10" && !reopened.automatic)
        check(runCatching { reopened.setAutomatic(true) }.isFailure)
        reopened.remove("10")
        check(reopened.accounts().isEmpty() && reopened.savedOwner == null)
    }

    @Test fun migrationPreservesRecoveryAndCooldownUntilExplicitLogout() {
        val vault = fixture.open()
        vault.save("10", fixture.first(), true)
        val payload = checkNotNull(vault.prefs.getString("password:10", null))
        check(vault.prefs.edit().clear().putString("owner", "10").putString("sealed", payload)
            .putBoolean("automatic", true).putLong("attempt", 501L).commit())
        val old = fixture.open()
        check(old.automatic && old.lastAttempt == 501L)
        check(old.accounts().single().remembered && !old.prefs.contains("sealed"))
        check(old.read("10").password == fixture.first().password && old.automatic && old.lastAttempt == 501L)
        old.save("20", fixture.second(), true)
        old.save("10", LoginSecret(fixture.first().email, ""), true)
        check(old.accounts().first().owner == "10" && !old.automatic)
        check(old.read("10").password.isEmpty() && old.read("20").password == fixture.second().password)
        check(!old.prefs.contains("password:10"))
    }

    @Test fun sheetRestoresLastLoginAndSwitchesWithNoPasswordCarryover() {
        val vault = fixture.open()
        vault.save("10", fixture.first(), true)
        vault.save("20", LoginSecret(fixture.second().email, ""), false)
        vault.save("10", fixture.first(), true)
        vault.setAutomatic(false)
        ui.setContent {
            MaterialTheme {
                LoginSheet(Site.R34, { error("unexpected dismissal") }, { error("unexpected submission") }, vault)
            }
        }
        fun label(id: Int) = fixture.app.getString(id)
        val password = ui.onNodeWithTag("signin-password")
        fun waitForPassword() {
            ui.waitUntil(8_000) { ui.onAllNodesWithText(label(R.string.login_privacy_auto)).fetchSemanticsNodes().isNotEmpty() }
        }
        fun pick(value: String) {
            ui.onNodeWithContentDescription(label(R.string.login_choose)).performClick()
            ui.onNodeWithText(value).performClick()
        }
        waitForPassword()
        ui.onNodeWithTag("signin-email").assertTextContains(fixture.first().email)
        ui.onNodeWithText(label(R.string.login_privacy_remember)).assertIsOn()
        ui.onNodeWithText(label(R.string.login_privacy_auto)).assertIsOff()
        ui.onNodeWithContentDescription(label(R.string.signin_form_show)).performClick()
        password.assertTextContains(fixture.first().password)
        pick(fixture.second().email)
        ui.onNodeWithText(label(R.string.login_privacy_remember)).assertIsOff()
        ui.onNodeWithContentDescription(label(R.string.signin_form_show)).assertExists()
        ui.onNodeWithTag("signin-email").assertTextContains(fixture.second().email)
        password.assertTextContains("")
        pick(fixture.first().email)
        waitForPassword()
        ui.onNodeWithTag("signin-email").performTextReplacement("new@example.invalid")
        password.assertTextContains("")
        ui.onNodeWithText(label(R.string.login_privacy_remember)).assertIsOff()
        check(!vault.automatic)
    }
}

// Opt-in only. Launch the two phases in separate instrumentations on the regression package.
class LoginRestartTest {
    @Test fun savedAccountSurvivesProcessRestart() {
        val stage = InstrumentationRegistry.getArguments().getString("haruLoginRestart")
        assumeTrue(stage == "seed" || stage == "verify")
        val fixture = LoginFixture("restart")
        check(fixture.app.packageName.endsWith(".regression.nativedebug"))
        if (stage == "seed") {
            fixture.reset()
            val vault = fixture.open()
            vault.save("10", fixture.first(), true)
            vault.save("20", fixture.second(), true)
            vault.setAutomatic(false)
            check(vault.prefs.edit().putInt("fixturePid", Process.myPid()).commit())
        } else try {
            val vault = fixture.open()
            val pid = vault.prefs.getInt("fixturePid", -1)
            check(pid > 0 && pid != Process.myPid())
            check(!vault.automatic && vault.savedOwner == "20")
            check(vault.accounts().map { it.owner } == listOf("20", "10"))
            check(vault.read("20").password == fixture.second().password)
            check(vault.read("10").password == fixture.first().password)
        } finally { fixture.reset() }
    }
}
