package com.hanestl.flule34

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.io.File
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin

internal enum class LayoutColumns(val key: String, private val fallback: Int) {
    VIDEO("columns", 1),
    SUBSCRIPTIONS("subscriptionColumns", 2);

    fun resolve(value: Any?): Int = when (value) {
        1 -> 1
        2 -> 2
        else -> fallback
    }

    fun read(prefs: SharedPreferences): Int = try {
        resolve(prefs.getInt(key, fallback))
    } catch (_: ClassCastException) {
        fallback
    }
}

internal const val notificationPrompted = "flule34.notifications.permission_prompted"
private const val translationModes = "flule34.settings.translation_display_modes"
private const val automaticTargets = "flule34.settings.automatic_translation_targets"
private val translationKinds = listOf("title", "category", "tag")

private val legacyKeys = mapOf(
    notificationPrompted to notificationPrompted,
    notifiedVersion to notifiedVersion,
    "translation_target_language" to "flule34.settings.translation_target_language",
    "flule34.translation.providers.v1" to "flule34.translation.providers.v1",
    "wifi_only_downloads" to "flule34.settings.wifi_only_downloads",
    "autoplay" to "autoplay",
    "loop_playback" to "loop",
    "video_preview_enabled" to "preview",
    "remember_playback_progress" to "rememberPlaybackProgress",
    "keep_screen_awake" to "keepScreenAwake",
    "background_playback" to "background",
    "default_content_orientation" to "defaultOrientation",
    "blur_thumbnails" to "blurThumbnails",
    "save_search_history" to "saveSearchHistory",
    "active_content_site" to "site",
    "navigation_order" to "navigationOrder",
    "library_scope_order" to "libraryOrder",
)

private val legacyFlags = setOf(
    notificationPrompted,
    "wifi_only_downloads", "autoplay", "loop_playback", "video_preview_enabled",
    "remember_playback_progress", "keep_screen_awake", "background_playback",
    "blur_thumbnails", "save_search_history",
)

private fun migratedQuality(value: Any?, fallback: String): String = when (value) {
    "automatic" -> "1080p"
    "highest" -> "auto"
    "p2160", "p1080", "p720", "p480", "p360" -> value.toString().drop(1) + "p"
    else -> fallback
}

private fun migratedModes(old: Map<String, Any>): String {
    val encoded = old["translation_display_modes"] as? String
    val valid = setOf("originalOnly", "chineseOnly", "bilingual")
    val legacy = old["translation_display_mode"] as? String
    val fallback = when {
        !encoded.isNullOrBlank() -> "bilingual"
        old["translation_enabled"] == false || legacy == "englishOnly" -> "originalOnly"
        else -> legacy?.takeIf { it in valid } ?: "bilingual"
    }
    val modes = encoded.orEmpty().split(',').mapNotNull { part ->
        val pair = part.split(':')
        if (pair.size != 2) null else pair[0].trim() to pair[1].trim()
    }.toMap()
    return translationKinds.joinToString(",") { kind ->
        val mode = modes[kind]?.takeIf { it in valid } ?: fallback
        "$kind:$mode"
    }
}

private fun migratedTargets(old: Map<String, Any>): String {
    val encoded = old["automatic_translation_targets"] as? String
    // An explicit empty set disables automation, even if a legacy mode still exists.
    if (encoded != null) {
        val names = encoded.split(',').map { it.trim() }.toSet()
        return translationKinds.filter { it in names }.joinToString(",")
    }
    return when (old["automatic_translation_mode"]) {
        "titlesOnly" -> "title"
        "allMissing" -> translationKinds.joinToString(",")
        else -> ""
    }
}

internal fun importedSettings(old: Map<String, Any>): Map<String, Any> = buildMap {
    when (val theme = old["theme"]) {
        "amoled" -> put("theme", "dark")
        "light", "dark", "system" -> put("theme", theme)
    }
    put(translationModes, migratedModes(old))
    put(automaticTargets, migratedTargets(old))
    put("columns", if ((old["video_layout"] ?: old["home_video_layout"]) == "doubleColumn") 2 else 1)
    put("subscriptionColumns", if (old["subscription_layout"] == "singleColumn") 1 else 2)
    put("autoplay", false)
    put("loop", true)
    put("quality", migratedQuality(old["playback_quality"], "1080p"))
    put("downloadQuality", migratedQuality(old["download_quality"], "auto"))
    put("askDownloadQuality", old["ask_download_quality"] as? Boolean ?: true)
    (old["download_concurrent_tasks"] as? String)?.let { value ->
        val limit = (value.trim().toIntOrNull() ?: 2).coerceIn(1, 4)
        put("flule34.settings.download_concurrent_tasks", limit.toString())
    }
    (old["network_playback_policy"] as? String)?.let { policy ->
        put("networkPlaybackPolicy", when (policy) {
            "dataSaver", "alwaysDefault" -> policy
            else -> "automatic"
        })
    }
    (old["fullscreen_orientation"] as? String)?.let {
        put("fullscreenOrientation", if (it == "device") it else "landscape")
    }
    (old["update_channel"] as? String)?.let {
        put("updateChannel", if (it == "prerelease") it else "stable")
    }
    put("language", when (old["language"]) {
        "simplifiedChinese" -> "zh"
        "english" -> "en"
        "japanese" -> "ja"
        "korean" -> "ko"
        else -> "system"
    })
    legacyKeys.forEach { (key, target) ->
        val value = old[key]
        if (key in legacyFlags) {
            if (value is Boolean) put(target, value)
        } else if (value is String) put(target, value)
    }
}

// The legacy reader is short-lived, so a failed migration can be retried safely.
private suspend fun readLegacySettings(file: File): Map<String, Any> {
    if (!file.exists()) return emptyMap()
    val prefix = "flule34.settings."
    val job = SupervisorJob()
    try {
        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
        return store.data.first().asMap().entries
            .filter { it.key.name.startsWith(prefix) || it.key.name == "flule34.translation.providers.v1" ||
                it.key.name == notifiedVersion || it.key.name == notificationPrompted }
            .associate { it.key.name.removePrefix(prefix) to it.value }
    } finally {
        job.cancelAndJoin()
    }
}

// KTX edit(commit = true) discards the result needed by callers handling write failures.
internal inline fun SharedPreferences.commitChanges(block: (SharedPreferences.Editor) -> Unit): Boolean =
    this.edit().also(block).commit()

internal suspend fun migrateSettings(
    file: File,
    prefs: SharedPreferences,
    legacyPreferences: () -> SharedPreferences? = { null },
): Boolean {
    if (prefs.getBoolean("importedSettingsV6", false)) return true
    val imported = prefs.getBoolean("importedSettingsV3", false)
    val importedV5 = prefs.getBoolean("importedSettingsV5", false)
    val importedV4 = importedV5 || prefs.getBoolean("importedSettingsV4", false)
    val old = if (importedV5) emptyMap() else try { readLegacySettings(file) } catch (_: IOException) { return false }
    return prefs.commitChanges { changes ->
        // SharedPreferences.getInstance() used Android XML, unlike the async settings store.
        if (!prefs.contains(notificationPrompted)) {
            val key = "flutter.$notificationPrompted"
            val prompted = try {
                val legacy = legacyPreferences()
                if (legacy != null && legacy.contains(key)) legacy.getBoolean(key, false) else null
            } catch (_: ClassCastException) {
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalStateException) {
                return false
            } catch (_: SecurityException) {
                return false
            }
            (prompted ?: old[notificationPrompted] as? Boolean)?.let { changes.putBoolean(notificationPrompted, it) }
        }
        importedSettings(old).forEach { (key, value) ->
            // Only backfill formats that earlier native imports did not support.
            if (importedV4 || key == notificationPrompted) return@forEach
            if (imported && key != "subscriptionColumns" && key != translationModes && key != automaticTargets) return@forEach
            if (!prefs.contains(key)) when (value) {
                is String -> changes.putString(key, value)
                is Int -> changes.putInt(key, value)
                is Boolean -> changes.putBoolean(key, value)
            }
        }
        changes.putBoolean("importedSettingsV3", true).putBoolean("importedSettingsV4", true)
            .putBoolean("importedSettingsV5", true).putBoolean("importedSettingsV6", true)
    }
}

internal suspend fun HaruApp.importSettings() {
    val name = "FlutterSharedPreferences"
    val imported = migrateSettings(preferencesDataStoreFile(name), prefs) {
        getSharedPreferences(name, android.content.Context.MODE_PRIVATE)
    }
    if (!imported) {
        logEvent(DiagnosticEvent.SETTINGS_READ_FAILURE)
    }
}
