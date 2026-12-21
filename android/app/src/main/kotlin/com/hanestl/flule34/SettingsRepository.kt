package com.hanestl.flule34

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.hanestl.flule34.downloads.LIMIT
import com.hanestl.flule34.downloads.TREE
import com.hanestl.flule34.downloads.WIFI

// Describe only the settings observed by each destination. In particular, never copy the
// entire preference file (which also holds translation profiles) into Compose state.
internal class SettingsSlice(
    val text: Set<String> = emptySet(),
    val flags: Set<String> = emptySet(),
    val columns: Set<LayoutColumns> = emptySet(),
) {
    val keys = text + flags + columns.map { it.key }
}

internal object UiSettings {
    private val accounts = Site.entries.mapTo(mutableSetOf()) { "account_${it.name}_id" }
    val order = SettingsSlice(text = setOf("navigationOrder", "libraryOrder"))
    val root = SettingsSlice(accounts + setOf("theme", "navigationOrder", "defaultOrientation"),
        setOf("dynamic", "idlePreload", PRIVATE_MODE))
    val feed = SettingsSlice(accounts + "defaultOrientation",
        setOf("blurThumbnails", "preview", "prefetch", PRIVATE_MODE, SAVE_GUEST_SEARCH),
        setOf(LayoutColumns.VIDEO))
    val library = SettingsSlice(setOf("libraryOrder"), setOf("blurThumbnails", "preview", "rememberPlaybackProgress"),
        LayoutColumns.entries.toSet())
    val downloads = SettingsSlice(setOf(TREE, LIMIT, "downloadQuality"), setOf(WIFI, "askDownloadQuality"))

    private val display = SettingsSlice(order.text + setOf("language", "theme"), setOf("dynamic"), LayoutColumns.entries.toSet())
    private val playback = SettingsSlice(setOf("quality", "networkPlaybackPolicy", "fullscreenOrientation", "videoCacheMiB"),
        setOf("loop", "preview", "keepScreenAwake", "background", "autoplay"))
    private val content = SettingsSlice(setOf("defaultOrientation"), setOf("blurThumbnails", "idlePreload", "prefetch"))
    private val privacy = SettingsSlice(accounts, setOf("saveSearchHistory", SAVE_GUEST_SEARCH, SAVE_VISITS,
        PRIVATE_MODE, "rememberPlaybackProgress"))
    private val about = SettingsSlice(text = setOf("updateChannel"))

    fun section(group: SettingsGroup) = when (group) {
        SettingsGroup.Display -> display
        SettingsGroup.Playback -> playback
        SettingsGroup.Content -> content
        SettingsGroup.Privacy -> privacy
        SettingsGroup.About -> about
    }
}

internal class SettingsRepository(private val prefs: SharedPreferences) {
    // Preserve the old map readers’ fallback on absent or incorrectly typed legacy settings.
    fun snapshot(slice: SettingsSlice): Map<String, Any> = buildMap {
        for (key in slice.text) {
            val value = try {
                prefs.getString(key, null)
            } catch (_: ClassCastException) {
                // The download limit used to be stored as a number.
                if (key == LIMIT) try { prefs.getInt(key, 2).toString() } catch (_: ClassCastException) { null }
                else null
            }
            if (value != null) put(key, value)
        }
        for (key in slice.flags) {
            if (!prefs.contains(key)) continue
            try { put(key, prefs.getBoolean(key, false)) } catch (_: ClassCastException) { /* Use the UI default. */ }
        }
        for (column in slice.columns) put(column.key, column.read(prefs))
    }

    @Composable
    fun values(slice: SettingsSlice): Map<String, Any> {
        var values by remember(this, slice) { mutableStateOf(snapshot(slice)) }
        DisposableEffect(this, slice) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                // A null key signals clear(). Read the entire small slice to publish batch edits together.
                if (key == null || key in slice.keys) values = snapshot(slice)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            // A write may have landed between composition and registration.
            values = snapshot(slice)
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return values
    }
}

@Composable
internal fun rememberPreferenceValues(prefs: SharedPreferences, slice: SettingsSlice = UiSettings.order): Map<String, Any> =
    remember(prefs) { SettingsRepository(prefs) }.values(slice)
