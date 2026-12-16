package com.hanestl.flule34

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hanestl.flule34.downloads.LIMIT
import com.hanestl.flule34.downloads.WIFI
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsRepositoryTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "settings-test-${UUID.randomUUID()}"
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @After fun cleanup() { context.deleteSharedPreferences(name) }

    @Test fun irrelevantWritesSkipReadsAndBatchChangesPublishTogether() {
        var reads = 0
        val watched = object : SharedPreferences by prefs {
            override fun getAll(): MutableMap<String, *> = error("Full preferences read")
            override fun getString(key: String?, defValue: String?): String? {
                reads++
                return prefs.getString(key, defValue)
            }
        }
        val feed = mutableListOf<Map<String, Any>>()
        val root = mutableListOf<Map<String, Any>>()
        ui.setContent {
            val a = rememberPreferenceValues(watched, UiSettings.root)
            val b = rememberPreferenceValues(watched, UiSettings.feed)
            SideEffect {
                if (root.lastOrNull() != a) root.add(a)
                if (feed.lastOrNull() != b) feed.add(b)
            }
        }
        ui.runOnIdle {
            reads = 0
            prefs.edit().putString(LIMIT, "4").putBoolean(WIFI, true).putString("site", "other").apply()
        }
        ui.runOnIdle {
            assertEquals(0, reads)
            prefs.edit().putInt("columns", 2).putBoolean("preview", false).apply()
        }
        ui.runOnIdle {
            assertEquals(1, root.size)
            assertEquals(2, feed.size)
            assertEquals(2, feed.last()["columns"])
            assertEquals(false, feed.last()["preview"])
            prefs.edit().putString("account_R34_id", "42").putString("theme", "dark").apply()
        }
        ui.runOnIdle {
            assertEquals("42", root.last()["account_R34_id"])
            assertEquals("42", feed.last()["account_R34_id"])
            assertEquals("dark", root.last()["theme"])
            assertFalse(feed.last().containsKey("theme"))
            prefs.edit().remove("account_R34_id").remove("preview").apply()
        }
        ui.runOnIdle {
            assertFalse(root.last().containsKey("account_R34_id"))
            assertFalse(feed.last().containsKey("account_R34_id"))
            assertFalse(feed.last().containsKey("preview"))
        }
    }

    @Test fun registrationAndChangingDestinationsReadCurrentValues() {
        val slice = mutableStateOf(UiSettings.downloads)
        var shown = emptyMap<String, Any>()
        ui.setContent {
            DisposableEffect(Unit) {
                prefs.edit().putInt(LIMIT, 3).putBoolean(WIFI, true).putInt("columns", 2).apply()
                onDispose { }
            }
            val values = rememberPreferenceValues(prefs, slice.value)
            SideEffect { shown = values }
        }
        ui.runOnIdle {
            assertEquals("3", shown[LIMIT])
            assertEquals(true, shown[WIFI])
            slice.value = UiSettings.section(SettingsGroup.Display)
        }
        ui.runOnIdle {
            assertEquals(2, shown["columns"])
            assertFalse(shown.containsKey(LIMIT))
            prefs.edit().putString(LIMIT, "4").putString("columns", "legacy").putInt("subscriptionColumns", 1).apply()
        }
        ui.runOnIdle {
            assertEquals(1, shown["columns"])
            assertEquals(1, shown["subscriptionColumns"])
            assertFalse(shown.containsKey(LIMIT))
            slice.value = UiSettings.downloads
        }
        ui.runOnIdle { assertEquals("4", shown[LIMIT]) }
    }
}
