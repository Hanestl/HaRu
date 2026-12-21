package com.hanestl.flule34

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class SettingsLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun bothSortEditorsInsetTheirContentAndKeepFullDragHandles() {
        ui.setContent {
            MaterialTheme {
                Box(Modifier.size(320.dp, 440.dp)) {
                    SettingsScreen(SettingsGroup.Display, emptyMap<String, Any>()) { error("Unexpected navigation") }
                }
            }
        }
        for (key in listOf("navigationOrder", "libraryOrder")) {
            val handle = ui.onNodeWithTag("order-$key-rule34video", useUnmergedTree = true)
            handle.performScrollTo().assertIsDisplayed()
            handle.assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
            val row = handle.onParent().getUnclippedBoundsInRoot()
            // 16 dp page padding plus 16 dp inside the group.
            check(kotlin.math.abs(row.left.value - 32f) < 1f) { "row start = ${row.left}" }
        }
    }

    @Test fun notificationAndFullscreenRowsAreSeparatedOnShortScreens() {
        ui.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.7f)) {
                MaterialTheme {
                    Box(Modifier.size(300.dp, 320.dp)) {
                        SettingsScreen(SettingsGroup.Playback, emptyMap<String, Any>()) { error("Unexpected navigation") }
                    }
                }
            }
        }
        val notification = ui.onNodeWithText(app.getString(R.string.downloads_notifications))
        val direction = ui.onNodeWithContentDescription(app.getString(R.string.haru_orientation))
        notification.assertHasClickAction().performScrollTo().assertIsDisplayed()
        val bounds = notification.getUnclippedBoundsInRoot()
        check(direction.getUnclippedBoundsInRoot().top >= bounds.bottom + 16.dp)
        direction.performScrollTo().assertIsDisplayed().performClick()
        ui.onNode(isPopup()).assertIsDisplayed()
        ui.onNode(hasAnyAncestor(isPopup()) and isSelected()).performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
    }

    @Test fun cancelVideoAndPageCleanupWithoutTouchingStoredData() {
        ui.setContent {
            MaterialTheme { PrivacySubpage(PrivacyPage.CLEANUP, emptyMap<String, Any>()) }
        }
        for (action in listOf(PrivacyAction.VIDEOS, PrivacyAction.PAGES)) {
            val row = hasText(app.getString(action.title)) and hasClickAction()
            ui.onNode(row).performScrollTo().assertIsDisplayed().performClick()
            ui.onNodeWithText(app.getString(action.hint)).assertIsDisplayed()
            ui.onNodeWithText(app.getString(android.R.string.cancel)).performClick()
            ui.onNodeWithText(app.getString(action.hint)).assertDoesNotExist()
            ui.onNode(row).assertIsDisplayed()
        }
    }

    @Test fun playbackCacheDefaultsToTwoGiBAndOffersSixChoices() {
        ui.setContent {
            MaterialTheme {
                SettingsScreen(SettingsGroup.Playback, emptyMap<String, Any>()) { error("Unexpected navigation") }
            }
        }
        val field = ui.onNodeWithContentDescription(app.getString(R.string.prefs_cache_limit))
        field.performScrollTo().assertTextContains("2 GB").performClick()
        val menu = hasAnyAncestor(isPopup())
        for (choice in listOf(app.getString(R.string.prefs_off), "512 MB", "1 GB", "2 GB", "5 GB", "10 GB")) {
            val option = ui.onNode(hasText(choice) and menu)
            if (choice == "2 GB") option.assertIsSelected() else option.assertIsNotSelected()
        }
        ui.onNode(hasText("2 GB") and menu).performClick()
        ui.onNode(isPopup()).assertDoesNotExist()
    }
}
