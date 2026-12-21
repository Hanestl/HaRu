package com.hanestl.flule34

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import coil3.SingletonImageLoader
import com.hanestl.flule34.account.LoginPrivacySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PrivacySubpage(page: PrivacyPage, values: Map<String, *>) {
    val app = app()
    var revision by remember { mutableIntStateOf(0) }
    val scopes = remember(values) { searchScopes(values) }
    var pending by remember(scopes) { mutableStateOf<PrivacyAction?>(null) }
    var counts by remember(scopes) { mutableStateOf<HistoryCounts?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding()) {
        when (page) {
            PrivacyPage.HISTORY -> RecordingPreferences(values) { pending = PrivacyAction.DISABLE }
            PrivacyPage.LOGIN -> LoginPrivacySettings()
            PrivacyPage.CLEANUP -> {
                var bytes by remember(scopes) { mutableStateOf<Map<PrivacyAction, Long>>(emptyMap()) }
                var failed by remember(scopes) { mutableStateOf(false) }
                val caches = listOf(PrivacyAction.IMAGES, PrivacyAction.VIDEOS, PrivacyAction.PAGES)
                LaunchedEffect(scopes, revision) {
                    failed = false
                    counts = null
                    bytes = emptyMap()
                    suspend fun <T> measure(read: suspend () -> T): T? = try {
                        withContext(Dispatchers.IO) { read() }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true; null }
                    counts = measure { app.store.historyCounts(scopes) }
                    for (cache in caches) {
                        val size = measure {
                            when (cache) {
                                PrivacyAction.IMAGES -> (SingletonImageLoader.get(app).diskCache?.size ?: 0L) +
                                    app.subscriptionAvatars.diskBytes() + app.profileSnapshots.avatars.diskBytes()
                                PrivacyAction.VIDEOS -> app.cacheMaintenance.videoBytes()
                                PrivacyAction.PAGES -> app.cacheMaintenance.pageBytes()
                                else -> error("Not a cache")
                            }
                        }
                        if (size != null) bytes = bytes + (cache to size)
                    }
                }
                val unknown = if (failed) "—" else "…"
                PreferenceGroup(R.string.prefs_cache) {
                    for (cache in caches) {
                        if (cache != caches.first()) PreferenceDivider()
                        CleanupRow(cache.title, bytes[cache]?.let { Formatter.formatShortFileSize(app, it) } ?: unknown) {
                            pending = cache
                        }
                    }
                }
                PreferenceGroup(R.string.prefs_history) {
                    for ((action, label, count) in listOf(
                        Triple(PrivacyAction.VISITS, R.string.privacy_visits, counts?.visits),
                        Triple(PrivacyAction.SEARCH, R.string.privacy_queries, counts?.searches?.values?.sum()),
                        Triple(PrivacyAction.PROGRESS, R.string.privacy_progress, counts?.progress),
                    )) {
                        if (action != PrivacyAction.VISITS) PreferenceDivider()
                        CleanupRow(label, count?.let { stringResource(R.string.privacy_count, it) } ?: unknown,
                            enabled = count != null && count > 0) { pending = action }
                    }
                }
                if (failed) TextButton(onClick = { revision++ }) { Text(stringResource(R.string.haru_retry)) }
                Text(stringResource(R.string.privacy_cleanup_scope), Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    pending?.let { action ->
        val searches = if (action == PrivacyAction.SEARCH) counts?.searches.orEmpty() else emptyMap()
        PrivacyConfirmation(action, searches, dismiss = { pending = null }) {
            revision++
            pending = null
        }
    }
}

@Composable
private fun CleanupRow(label: Int, value: String, enabled: Boolean = true, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        PreferenceText(stringResource(label), value, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.feed_clear),
            tint = if (enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun RecordingPreferences(values: Map<String, *>, disable: () -> Unit) {
    val prefs = app().prefs
    val policy = SearchPolicy.read(values)
    PreferenceGroup {
        SettingsSwitch(R.string.device_record_visits, values[SAVE_VISITS] == true, R.string.device_visits_hint) {
            prefs.edit { putBoolean(SAVE_VISITS, it) }
        }
        PreferenceDivider()
        SettingsSwitch(R.string.haru_remember, values["rememberPlaybackProgress"] != false, R.string.haru_remember_hint) {
            if (!it) disable() else prefs.edit { putBoolean("rememberPlaybackProgress", true) }
        }
        PreferenceDivider()
        val options = SearchPolicy.entries.associate { it.name to stringResource(it.label) }
        SettingsDropdown(R.string.haru_history, options, policy.name, R.string.haru_history_hint) { selected ->
            val item = SearchPolicy.valueOf(selected)
            prefs.edit {
                putBoolean("saveSearchHistory", item.account)
                putBoolean(SAVE_GUEST_SEARCH, item.guest)
            }
        }
    }
}

@Composable
internal fun PrivacyConfirmation(
    action: PrivacyAction, searches: Map<SearchScope, Long>, dismiss: () -> Unit, done: () -> Unit,
) {
    val app = app()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var selected by remember(searches) { mutableStateOf(emptySet<SearchScope>()) }
    val search = action == PrivacyAction.SEARCH
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text(stringResource(action.title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(action.hint))
                for ((entry, count) in searches) {
                    val checked = entry in selected
                    val enabled = !busy && count > 0
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled,
                        role = Role.Checkbox) { include -> selected = if (include) selected + entry else selected - entry },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, enabled = enabled, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        val label = if (entry.guest) R.string.device_clear_search else R.string.privacy_search
                        Text(stringResource(label, entry.site.label), Modifier.weight(1f))
                        Text(count.toString(), Modifier.padding(start = 4.dp))
                    }
                }
                if (failed) Text(stringResource(R.string.privacy_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !busy) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton(enabled = !busy && (!search || selected.isNotEmpty()), onClick = {
                busy = true
                failed = false
                scope.launch {
                    try {
                        action.execute(app, selected)
                        done()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                    finally { busy = false }
                }
            }) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp))
                else Text(stringResource(if (action == PrivacyAction.DISABLE) R.string.privacy_disable else R.string.feed_clear))
            }
        })
}
