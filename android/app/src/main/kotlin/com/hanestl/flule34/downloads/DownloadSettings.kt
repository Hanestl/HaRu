package com.hanestl.flule34.downloads

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import kotlinx.coroutines.launch

internal fun permissionSettings(packageName: String, notifications: Boolean): List<Intent> = buildList {
    if (notifications && Build.VERSION.SDK_INT >= 26) {
        add(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }
    add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
}

private fun Context.openPermissionSettings(notifications: Boolean) {
    for (intent in permissionSettings(packageName, notifications)) {
        try {
            startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            continue
        }
    }
    downloadToast(R.string.haru_failed)
}

@Composable
internal fun NotificationSettingsRow() {
    val context = LocalContext.current
    val manager = remember(context) { NotificationManagerCompat.from(context) }
    var allowed by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    LifecycleResumeEffect(manager) {
        allowed = manager.areNotificationsEnabled()
        onPauseOrDispose {}
    }
    PreferenceAction(stringResource(R.string.downloads_notifications), Icons.Outlined.Notifications,
        stringResource(if (allowed) R.string.prefs_allowed else R.string.prefs_blocked) + " · " +
            stringResource(R.string.downloads_notifications_hint), trailing = Icons.AutoMirrored.Filled.OpenInNew) {
        context.openPermissionSettings(true)
    }
}

@Composable
internal fun DownloadPermissionDialog(notifications: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.downloads_settings)) },
        text = { Text(stringResource(if (notifications) R.string.downloads_permission else R.string.downloads_write_permission)) },
        dismissButton = { TextButton(dismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton({ dismiss(); context.openPermissionSettings(notifications) }) {
                Text(stringResource(R.string.downloads_open_settings))
            }
        })
}

internal enum class PermissionStep {
    NONE, NOTIFICATIONS, STORAGE;

    fun canProceed(granted: Boolean?) = this != STORAGE || granted == true
}

internal fun permissionStep(sdk: Int, download: Boolean, customFolder: Boolean, prompted: Boolean) = when {
    sdk >= 33 && !prompted -> PermissionStep.NOTIFICATIONS
    sdk <= 28 && download && !customFolder -> PermissionStep.STORAGE
    else -> PermissionStep.NONE
}

@Composable
internal fun permissionGate(app: HaruApp, download: Boolean = true): (() -> Unit) -> Unit {
    val context = LocalContext.current
    fun markPrompted() {
        app.prefs.edit { putBoolean(notificationPrompted, true) }
    }
    return rememberPermissionGate(download, ::markPrompted) {
        val step = permissionStep(Build.VERSION.SDK_INT, download, app.downloadTree != null,
            app.prefs.getBoolean(notificationPrompted, false))
        if (step == PermissionStep.NONE) return@rememberPermissionGate null
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS
            else Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            if (step == PermissionStep.NOTIFICATIONS) markPrompted()
            null
        } else PermissionRequest(step, permission)
    }
}

internal data class PermissionRequest(val step: PermissionStep, val name: String)

@Composable
internal fun rememberPermissionGate(
    download: Boolean,
    markPrompted: () -> Unit,
    required: () -> PermissionRequest?,
): (() -> Unit) -> Unit {
    var pending by remember { mutableStateOf<Pair<PermissionRequest, () -> Unit>?>(null) }
    var denied by remember { mutableStateOf<PermissionStep?>(null) }
    denied?.let { DownloadPermissionDialog(it == PermissionStep.NOTIFICATIONS) { denied = null } }
    fun finish(result: Map<String, Boolean>, failed: Boolean = false) {
        val (request, action) = pending ?: return
        pending = null
        val granted = result[request.name]
        if (request.step == PermissionStep.NOTIFICATIONS && granted != null) markPrompted()
        if (download && (granted == false || failed && request.step == PermissionStep.STORAGE)) denied = request.step
        if (request.step.canProceed(granted)) action()
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { finish(it) }
    return gate@{ action ->
        if (pending != null) return@gate
        val request = required() ?: return@gate action()
        pending = request to action
        try {
            launcher.launch(arrayOf(request.name))
        } catch (_: ActivityNotFoundException) {
            finish(emptyMap(), failed = true)
        } catch (_: SecurityException) {
            finish(emptyMap(), failed = true)
        }
    }
}

@Composable
internal fun DownloadSettings(values: Map<String, *>) {
    val app = app()
    val context = LocalContext.current
    val path = values[TREE] as? String
    val scope = rememberCoroutineScope()
    var changing by remember { mutableStateOf(false) }
    fun select(tree: Uri?) {
        if (changing) return
        changing = true
        scope.launch {
            try { DownloadDestinations.select(app, tree) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { context.downloadToast(R.string.downloads_storage) }
            finally { changing = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) select(uri)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        PreferenceGroup {
            val options = mapOf("ask" to stringResource(R.string.downloads_ask)) + qualityOptions()
            val quality = if (values["askDownloadQuality"] != false) "ask" else values["downloadQuality"] as? String ?: "auto"
            SettingsDropdown(R.string.downloads_quality_title, options, quality.takeIf { it in options } ?: "auto") { next ->
                app.prefs.edit {
                    putBoolean("askDownloadQuality", next == "ask")
                    if (next != "ask") putString("downloadQuality", next)
                }
            }
            PreferenceDivider()
            SettingsSwitch(R.string.downloads_wifi, app.wifiOnly, R.string.downloads_wifi_hint) { enabled ->
                app.prefs.edit { putBoolean(WIFI, enabled) }
            }
            PreferenceDivider()
            SettingsDropdown(R.string.downloads_concurrency, (1..4).associate { it.toString() to it.toString() },
                app.parallelism.toString()) { count ->
                app.prefs.edit { putString(LIMIT, count) }
                app.downloadSlots.drain()
            }
        }
        PreferenceGroup(R.string.prefs_storage) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Folder, null)
                    val folder = path?.toUri()?.lastPathSegment ?: "Download/$PUBLIC_FOLDER"
                    Text(stringResource(R.string.downloads_path_label, folder), Modifier.padding(start = 12.dp))
                }
                TextButton(enabled = !changing, onClick = { picker.launch(path?.toUri()) }) { Text(stringResource(R.string.downloads_choose)) }
                if (path != null) TextButton(enabled = !changing, onClick = { select(null) }) {
                    Text(stringResource(R.string.downloads_reset))
                }
            }
        }
        PreferenceGroup(R.string.prefs_access) { NotificationSettingsRow() }
    }
}
