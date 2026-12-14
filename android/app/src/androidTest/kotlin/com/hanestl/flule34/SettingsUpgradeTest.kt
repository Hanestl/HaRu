package com.hanestl.flule34

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsUpgradeTest {
    private fun fixture(test: suspend (File, SharedPreferences) -> Unit) = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".nativedebug"))
        val name = "upgrade-${UUID.randomUUID()}"
        val file = File(context.cacheDir, "$name.preferences_pb")
        try {
            test(file, context.getSharedPreferences(name, Context.MODE_PRIVATE))
        } finally {
            context.deleteSharedPreferences(name)
            file.delete()
        }
    }

    private suspend fun writeLegacy(file: File) {
        val job = SupervisorJob()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            store.edit { data ->
                data[stringPreferencesKey("flule34.settings.language")] = "japanese"
                data[stringPreferencesKey("flule34.settings.theme")] = "dark"
                data[stringPreferencesKey("flule34.settings.video_layout")] = "doubleColumn"
                data[stringPreferencesKey("flule34.settings.subscription_layout")] = "singleColumn"
                data[stringPreferencesKey("flule34.settings.default_content_orientation")] = "music"
                data[booleanPreferencesKey("flule34.settings.ask_download_quality")] = false
                data[stringPreferencesKey("flule34.settings.download_quality")] = "p720"
                data[booleanPreferencesKey("flule34.settings.wifi_only_downloads")] = true
                data[booleanPreferencesKey("flule34.notifications.permission_prompted")] = true
                data[booleanPreferencesKey("flule34.settings.translation_enabled")] = false
                data[stringPreferencesKey("flule34.settings.automatic_translation_mode")] = "allMissing"
                data[stringPreferencesKey("flule34.settings.translation_target_language")] = "korean"
                data[stringPreferencesKey("unrelated")] = "ignored"
            }
        } finally { job.cancelAndJoin() }
    }

    @Test fun importedLanguageAppliesToMediaAndDownloadResourcesWithoutChangingSystem() = fixture { file, prefs ->
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val original = base.resources.configuration.locales
        writeLegacy(file)
        assertTrue(migrateSettings(file, prefs))
        val imported = base.withHaruLanguage(prefs.getString("language", null))
        assertEquals("メディアを再生中", imported.getString(R.string.player_notification))
        val labels = mapOf(
            "en" to ("Playing media" to "Background task in progress"),
            "zh" to ("正在播放媒体" to "后台任务进行中"),
            "ja" to ("メディアを再生中" to "バックグラウンドで実行中"),
            "ko" to ("미디어 재생 중" to "백그라운드 작업 중"),
        )
        for ((tag, expected) in labels) {
            val localized = base.withHaruLanguage(tag)
            assertEquals(expected.first, localized.getString(R.string.player_notification))
            assertEquals(expected.second, localized.getString(R.string.downloads_background))
        }
        assertSame(base, base.withHaruLanguage("system"))
        assertSame(base, base.withHaruLanguage("invalid"))
        assertEquals(original, base.resources.configuration.locales)
    }

    @Test fun importIsReadOnlyAndKeepsNewerNativeChoices() = fixture { file, prefs ->
        writeLegacy(file)
        val bytes = file.readBytes()
        prefs.edit().putString("theme", "light").commit()
        assertTrue(migrateSettings(file, prefs))
        assertEquals("ja", prefs.getString("language", null))
        assertEquals("light", prefs.getString("theme", null))
        assertEquals(2, prefs.getInt("columns", 0))
        assertEquals(1, prefs.getInt("subscriptionColumns", 0))
        assertEquals("music", prefs.getString("defaultOrientation", null))
        assertFalse(prefs.getBoolean("askDownloadQuality", true))
        assertEquals("720p", prefs.getString("downloadQuality", null))
        assertTrue(prefs.getBoolean("flule34.settings.wifi_only_downloads", false))
        assertTrue(prefs.getBoolean(notificationPrompted, false))
        assertEquals("korean", prefs.getString("flule34.settings.translation_target_language", null))
        assertEquals("title,category,tag", prefs.getString("flule34.settings.automatic_translation_targets", null))
        assertFalse(prefs.contains("unrelated"))
        prefs.edit().putString("language", "ko").commit()
        assertTrue(migrateSettings(file, prefs))
        assertEquals("ko", prefs.getString("language", null))
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun existingImportOnlyBackfillsMissingSubscriptionLayout() = fixture { file, prefs ->
        writeLegacy(file)
        prefs.edit().putBoolean("importedSettingsV3", true).putInt("columns", 1).commit()
        assertTrue(migrateSettings(file, prefs))
        assertEquals(1, prefs.getInt("subscriptionColumns", 0))
        assertEquals(1, prefs.getInt("columns", 0))
        assertFalse(prefs.contains("theme"))
        assertFalse(prefs.contains("defaultOrientation"))
        prefs.edit().putInt("subscriptionColumns", 2).commit()
        assertTrue(migrateSettings(file, prefs))
        assertEquals(2, prefs.getInt("subscriptionColumns", 0))
    }

    @Test fun v3ImportBackfillsTranslationOnceAndKeepsExplicitOptOut() = fixture { file, prefs ->
        writeLegacy(file)
        val original = file.readBytes()
        val modes = "flule34.settings.translation_display_modes"
        val targets = "flule34.settings.automatic_translation_targets"
        prefs.edit().putBoolean("importedSettingsV3", true).putInt("subscriptionColumns", 2)
            .putString(targets, "").commit()
        assertTrue(migrateSettings(file, prefs))
        assertEquals("title:originalOnly,category:originalOnly,tag:originalOnly", prefs.getString(modes, null))
        assertEquals("", prefs.getString(targets, null))
        assertEquals(2, prefs.getInt("subscriptionColumns", 0))
        assertFalse(prefs.contains("theme"))
        prefs.edit().remove(modes).commit()
        assertTrue(migrateSettings(file, prefs))
        assertFalse(prefs.contains(modes))
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun v4OnlyBackfillsNotificationDecisionOnce() = fixture { file, prefs ->
        writeLegacy(file)
        prefs.edit().putBoolean("importedSettingsV4", true).commit()
        assertTrue(migrateSettings(file, prefs))
        assertTrue(prefs.getBoolean(notificationPrompted, false))
        assertFalse(prefs.contains("theme"))
        assertFalse(prefs.contains("subscriptionColumns"))
        prefs.edit().remove(notificationPrompted).commit()
        assertTrue(migrateSettings(file, prefs))
        assertFalse(prefs.contains(notificationPrompted))
    }

    private suspend fun withLegacyXml(test: suspend (SharedPreferences) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName.endsWith(".nativedebug"))
        val name = "legacy-xml-${UUID.randomUUID()}"
        try {
            test(context.getSharedPreferences(name, Context.MODE_PRIVATE))
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun legacyXmlNotificationFlagBackfillsV5OnceWithoutReimportingSettings() = fixture { file, prefs ->
        withLegacyXml { xml ->
            val key = "flutter.flule34.notifications.permission_prompted"
            assertTrue(xml.edit().putBoolean(key, true).putString("flutter.unrelated", "ignored").commit())
            assertTrue(prefs.edit().putBoolean("importedSettingsV5", true).commit())
            assertTrue(migrateSettings(file, prefs) { xml })
            assertTrue(prefs.getBoolean(notificationPrompted, false))
            assertFalse(prefs.contains("flutter.unrelated"))
            assertFalse(prefs.contains("language"))
            assertTrue(xml.getBoolean(key, false))
            assertTrue(prefs.edit().remove(notificationPrompted).commit())
            assertTrue(migrateSettings(file, prefs) { error("completed import reopened legacy XML") })
            assertFalse(prefs.contains(notificationPrompted))
        }
    }

    @Test fun legacyXmlTakesPriorityOverDataStoreButNeverOverNativeChoice() = fixture { file, prefs ->
        writeLegacy(file)
        withLegacyXml { xml ->
            assertTrue(xml.edit().putBoolean("flutter.flule34.notifications.permission_prompted", false).commit())
            assertTrue(migrateSettings(file, prefs) { xml })
            assertFalse(prefs.getBoolean(notificationPrompted, true))
            assertEquals("ja", prefs.getString("language", null))
            assertTrue(prefs.edit().remove("importedSettingsV6").commit())
            assertTrue(migrateSettings(file, prefs) { error("must preserve existing native value") })
            assertFalse(prefs.getBoolean(notificationPrompted, true))
        }
    }

    @Test fun malformedLegacyXmlFlagDoesNotBlockOtherSettings() = fixture { file, prefs ->
        withLegacyXml { xml ->
            assertTrue(xml.edit().putString("flutter.flule34.notifications.permission_prompted", "true").commit())
            assertTrue(migrateSettings(file, prefs) { xml })
            assertFalse(prefs.contains(notificationPrompted))
            assertEquals("system", prefs.getString("language", null))
        }
    }

    @Test fun unavailableLegacyXmlLeavesImportRetryable() = fixture { file, prefs ->
        writeLegacy(file)
        val source = file.readBytes()
        assertTrue(prefs.edit().putString("theme", "light").commit())
        val before = prefs.all
        for (failure in listOf(SecurityException(), IllegalStateException())) {
            assertFalse(migrateSettings(file, prefs) { throw failure })
            assertEquals(before, prefs.all)
            assertArrayEquals(source, file.readBytes())
        }
        val cancelled = CancellationException("cancelled import")
        try {
            migrateSettings(file, prefs) { throw cancelled }
            fail("Migration swallowed cancellation")
        } catch (e: CancellationException) {
            assertSame(cancelled, e)
        }
        assertEquals(before, prefs.all)
        withLegacyXml { xml ->
            assertTrue(xml.edit().putBoolean("flutter.$notificationPrompted", false).commit())
            assertTrue(migrateSettings(file, prefs) { xml })
            assertTrue(prefs.getBoolean("importedSettingsV6", false))
            assertFalse(prefs.getBoolean(notificationPrompted, true))
            assertEquals("ja", prefs.getString("language", null))
            assertEquals("light", prefs.getString("theme", null))
            assertArrayEquals(source, file.readBytes())
        }
    }

    @Test fun damagedSourceIsPreservedAndRetryable() = fixture { file, prefs ->
        val broken = byteArrayOf(10, 100, 1)
        file.writeBytes(broken)
        assertFalse(migrateSettings(file, prefs))
        assertArrayEquals(broken, file.readBytes())
        assertTrue(prefs.all.isEmpty())
        assertTrue(file.delete())
        writeLegacy(file)
        assertTrue(migrateSettings(file, prefs))
        assertEquals("ja", prefs.getString("language", null))
    }
}
