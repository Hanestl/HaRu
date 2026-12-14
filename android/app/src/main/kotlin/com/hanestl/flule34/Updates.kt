package com.hanestl.flule34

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

private val http by lazy { OkHttpClient() }
private val metadataClient by lazy { http.newBuilder().followSslRedirects(false).callTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build() }

private fun fetch(url: String) = http.newCall(Request.Builder().url(url).build()).execute()

internal suspend fun latest(preview: Boolean): Release? = withContext(Dispatchers.IO) {
    lookupRelease(metadataClient, preview, BuildConfig.VERSION_NAME.substringBefore("-native-dev"),
        allowLegacyArm64 = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a")
}

@Composable
internal fun UpdatePrompt(item: Release, onDismiss: () -> Unit, onDetails: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.haru_new_version, item.version)) },
        text = {
            if (item.notes.isNotBlank()) Text(item.notes, Modifier.verticalScroll(rememberScrollState()), maxLines = 12)
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.haru_later)) } },
        confirmButton = { Button(onDetails) { Text(stringResource(R.string.haru_details)) } })
}

@Composable
internal fun StartupUpdate(onDetails: (Release) -> Unit) {
    if (BuildConfig.DEBUG) return
    val app = app()
    var prompt by remember { mutableStateOf<Release?>(null) }
    LaunchedEffect(app) {
        val (channel, item) = app.startupRelease.await() ?: return@LaunchedEffect
        if (channel != app.prefs.getString("updateChannel", "stable")) return@LaunchedEffect
        if (app.prefs.getString(notifiedVersion, null) == item.version) return@LaunchedEffect
        prompt = item
    }
    prompt?.let { item ->
        LaunchedEffect(item.version) { app.prefs.edit { putString(notifiedVersion, item.version) } }
        UpdatePrompt(item, { prompt = null }, { prompt = null; onDetails(item) })
    }
}

@Suppress("DEPRECATION")
private suspend fun install(context: Context, release: Release) = withContext(Dispatchers.IO) {
    require(!BuildConfig.DEBUG && release.apk.startsWith("$releaseRepository/download/"))
    require(release.hash.length == 64 && release.size in 1..500_000_000L)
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
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val action = Intent(context, InstallResultReceiver::class.java).setAction(MainActivity.ACTION_INSTALL_COMMIT)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, action, flags).intentSender)
            }
        } catch (e: Exception) { installer.abandonSession(id); throw e }
    } finally { file.delete() }
}

@Composable
internal fun Updates(initial: Release? = null) {
    val prefs = app().prefs
    UpdatePage(initial) { latest(prefs.getString("updateChannel", "stable") == "prerelease") }
}

@Composable
internal fun UpdatePage(initial: Release?, checkRelease: suspend () -> Release?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by remember(initial) { mutableStateOf(initial) }
    var checking by remember(initial) { mutableStateOf(initial == null) }
    var checkFailed by remember(initial) { mutableStateOf(false) }
    var installing by remember { mutableStateOf(false) }
    var actionFailed by remember { mutableStateOf(false) }
    if (!BuildConfig.DEBUG) DisposableEffect(Unit) {
        InstallResultReceiver.listener = { code, _ -> actionFailed = code != PackageInstaller.STATUS_SUCCESS }
        onDispose { InstallResultReceiver.listener = null }
    }
    if (checking) {
        LaunchedEffect(initial) {
            try {
                release = checkRelease()
                checkFailed = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { checkFailed = true }
            finally { checking = false }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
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
                if (installing) return@Button
                installing = true
                actionFailed = false
                scope.launch {
                    try {
                        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
                        } else install(context, item)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { actionFailed = true }
                    finally { installing = false }
                }
            }) {
                Icon(Icons.Default.SystemUpdateAlt, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.haru_install))
            }
        }
        if (installing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (actionFailed) Text(stringResource(R.string.haru_failed), color = MaterialTheme.colorScheme.error)
    }
}
