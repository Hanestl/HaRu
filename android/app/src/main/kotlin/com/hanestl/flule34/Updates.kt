package com.hanestl.flule34

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

// Bound the entire APK transfer even if a slow server never hits the read timeout.
private val apkClient by lazy { OkHttpClient.Builder().callTimeout(15, TimeUnit.MINUTES).build() }
private val metadataClient by lazy { apkClient.newBuilder().followSslRedirects(false).callTimeout(10, TimeUnit.SECONDS).build() }

private fun fetch(url: String) = apkClient.newCall(Request.Builder().url(url).build()).execute()

internal suspend fun latest(preview: Boolean): Release? = withContext(Dispatchers.IO) {
    lookupRelease(metadataClient, preview, BuildConfig.VERSION_NAME.substringBefore("-native-dev"),
        allowLegacyArm64 = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a")
}

@Composable
internal fun UpdatePrompt(
    item: Release, onDismiss: () -> Unit, onUpdate: () -> Unit,
    installing: Boolean = false, failed: Boolean = false,
) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.haru_new_version, item.version)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.notes.isNotBlank()) {
                    Text(item.notes, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
                }
                when {
                    installing -> Row(verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(Modifier.weight(1f))
                        TextButton(onDismiss) { Text(stringResource(R.string.haru_hide_update)) }
                    }
                    !item.installable -> Text(stringResource(R.string.haru_update_unavailable))
                    failed -> Text(stringResource(R.string.haru_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        dismissButton = {
            TextButton(onDismiss, enabled = !installing) { Text(stringResource(R.string.haru_later)) }
        },
        confirmButton = {
            Button(onUpdate, enabled = !installing && item.installable) { Text(stringResource(R.string.haru_update_now)) }
        })
}

// Both entry points use one activity-scoped operation, including while Android owns the UI.
internal class UpdateInstallFlow(
    private val scope: CoroutineScope,
    private val canInstall: () -> Boolean,
    private val installRelease: suspend (Release) -> Unit,
) {
    var prompt by mutableStateOf<Release?>(null)
    var active by mutableStateOf<Release?>(null)
        private set
    val busy get() = active != null
    var failed by mutableStateOf<Release?>(null)
        private set
    private var pendingPermission: Release? = null

    // Only the prompt goes away. The update page still observes this operation and its result.
    fun dismissPrompt() {
        prompt = null
    }

    fun start(item: Release, requestPermission: () -> Unit) {
        if (busy || !item.installable) return
        active = item
        failed = null
        try {
            if (canInstall()) submit(item) else {
                pendingPermission = item
                requestPermission()
            }
        } catch (_: RuntimeException) {
            pendingPermission = null
            failed = item
            active = null
        }
    }

    fun permissionReturned() {
        val item = pendingPermission ?: return
        pendingPermission = null
        // Settings result codes vary; recheck the permission and never reopen settings in a loop.
        submit(item)
    }

    private fun submit(item: Release) {
        scope.launch {
            try {
                check(canInstall())
                installRelease(item)
                if (prompt == item) prompt = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = item }
            finally { active = null }
        }
    }
}

private class UpdateModel(context: Context) : ViewModel() {
    val flow = UpdateInstallFlow(viewModelScope, {
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()
    }) { item -> install(context, item) }
}

internal class UpdateInstaller(val flow: UpdateInstallFlow, private val requestPermission: () -> Unit) {
    fun start(item: Release) = flow.start(item, requestPermission)
}

@Composable
internal fun rememberUpdateInstaller(): UpdateInstaller {
    val context = LocalContext.current.applicationContext
    val model: UpdateModel = viewModel { UpdateModel(context) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        model.flow.permissionReturned()
    }
    return remember(model, settings) {
        UpdateInstaller(model.flow) {
            if (Build.VERSION.SDK_INT >= 26) {
                settings.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
            } else {
                model.flow.permissionReturned()
            }
        }
    }
}

@Composable
internal fun StartupUpdate(installer: UpdateInstaller) {
    if (BuildConfig.DEBUG) return
    val app = app()
    val flow = installer.flow
    LaunchedEffect(app) {
        val (channel, item) = app.startupRelease.await() ?: return@LaunchedEffect
        if (channel != app.prefs.getString("updateChannel", "stable")) return@LaunchedEffect
        if (app.prefs.getString(notifiedVersion, null) == item.version) return@LaunchedEffect
        if (!flow.busy) flow.prompt = item
    }
    flow.prompt?.let { item ->
        LaunchedEffect(item.version) { app.prefs.edit { putString(notifiedVersion, item.version) } }
        UpdatePrompt(item, flow::dismissPrompt, { installer.start(item) },
            installing = flow.busy, failed = flow.failed == item)
    }
}

@Suppress("DEPRECATION")
private suspend fun install(context: Context, release: Release) = withContext(Dispatchers.IO) {
    require(!BuildConfig.DEBUG && release.apk.startsWith("$releaseRepository/download/"))
    require(release.installable)
    val file = File.createTempFile("haru-", ".apk", context.cacheDir)
    try {
        fetch(release.apk).use { response ->
            check(response.isSuccessful)
            val digest = MessageDigest.getInstance("SHA-256")
            val input = response.body!!.byteStream()
            val buffer = ByteArray(65536)
            var size = 0L
            file.outputStream().use { out ->
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    require(size <= release.size)
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
            require(size == release.size && digest.digest().joinToString("") { "%02x".format(it) } == release.hash)
        }
        val pm = context.packageManager
        val apk = requireNotNull(pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES))
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        require(apk.packageName == context.packageName)
        require(release.acceptsArchive(apk.versionName, PackageInfoCompat.getLongVersionCode(apk),
            PackageInfoCompat.getLongVersionCode(installed)))
        require(!apk.signatures.isNullOrEmpty() && apk.signatures.contentEquals(installed.signatures))
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        val result = CompletableDeferred<Boolean>()
        InstallResultReceiver.results[id] = result
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // A successful self-update can stop this process before the outer finally runs.
                file.delete()
                val action = Intent(context, InstallResultReceiver::class.java)
                    .setAction(MainActivity.ACTION_INSTALL_COMMIT)
                    .putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                ensureActive()
                session.commit(PendingIntent.getBroadcast(context, id, action, flags).intentSender)
            }
        } catch (e: Exception) {
            InstallResultReceiver.results.remove(id)
            installer.abandonSession(id)
            throw e
        }
        try {
            // A missing vendor callback must not block retries forever.
            val success = withTimeoutOrNull(5 * 60_000L) { result.await() }
            if (success == null) runCatching { installer.abandonSession(id) }
            check(success == true)
        } finally { InstallResultReceiver.results.remove(id) }
    } finally { file.delete() }
}

@Composable
internal fun Updates(installer: UpdateInstaller) {
    val prefs = app().prefs
    UpdatePage(null, installer) { latest(prefs.getString("updateChannel", "stable") == "prerelease") }
}

@Composable
private fun InstallStatus(flow: UpdateInstallFlow) {
    val active = flow.active
    if (active != null) {
        Text(stringResource(R.string.haru_updating_version, active.version))
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else flow.failed?.let { failed ->
        Text(stringResource(R.string.haru_install_failed_version, failed.version),
            color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun UpdatePage(
    initial: Release?, installer: UpdateInstaller = rememberUpdateInstaller(),
    checkRelease: suspend () -> Release?,
) {
    val context = LocalContext.current
    var release by remember(initial) { mutableStateOf(initial) }
    var checking by remember(initial) { mutableStateOf(initial == null) }
    var checkFailed by remember(initial) { mutableStateOf(false) }
    val installing = installer.flow.busy
    var actionFailed by remember { mutableStateOf(false) }
    if (checking) {
        LaunchedEffect(initial) {
            try {
                release = checkRelease()
                checkFailed = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { checkFailed = true }
            finally { checking = false }
        }
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            InstallStatus(installer.flow)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        return
    }
    val item = release
    val icon = when {
        checkFailed -> Icons.Outlined.ErrorOutline
        item != null -> Icons.Default.SystemUpdate
        else -> Icons.Outlined.CheckCircleOutline
    }
    val message = when {
        checkFailed -> stringResource(R.string.haru_check_failed)
        item != null -> stringResource(R.string.haru_new_version, item.version)
        else -> stringResource(R.string.haru_current)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // An install can outlive the prompt and a separate metadata request for another version.
        InstallStatus(installer.flow)
        Icon(icon, null, Modifier.size(72.dp))
        Spacer(Modifier.height(16.dp))
        Text(message, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.haru_current_version, BuildConfig.VERSION_NAME), textAlign = TextAlign.Center)
        if (item != null) {
            Spacer(Modifier.height(20.dp))
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(16.dp)) {
                    Text("HaRu ${item.version}", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.haru_release_version, item.version))
                    if (item.notes.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text(item.notes, maxLines = 10, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Button(enabled = !installing, modifier = Modifier.fillMaxWidth(), onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, item.page.toUri()))
                    actionFailed = false
                } catch (_: android.content.ActivityNotFoundException) { actionFailed = true }
            }) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.haru_view_release))
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(enabled = !installing, modifier = Modifier.fillMaxWidth(), onClick = {
            release = null
            actionFailed = false
            checking = true
        }) {
            Icon(Icons.Default.Refresh, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.haru_recheck))
        }
        if (!BuildConfig.DEBUG && item != null && item.installable) {
            Spacer(Modifier.height(12.dp))
            Button(enabled = !installing, modifier = Modifier.fillMaxWidth(), onClick = {
                actionFailed = false
                installer.start(item)
            }) {
                Icon(Icons.Default.SystemUpdateAlt, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.haru_install))
            }
        }
        if (actionFailed) {
            Text(stringResource(R.string.haru_failed), color = MaterialTheme.colorScheme.error)
        }
    }
}
