package com.hanestl.flule34

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.ui.graphics.Color
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.os.Build
import android.text.format.Formatter
import kotlinx.coroutines.*
import java.io.IOException

private fun diagnosticSummary() =
    "HaRu ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
        "${BuildConfig.APPLICATION_ID}\nAndroid ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}\n" +
        "${Build.MANUFACTURER} ${Build.MODEL} · ${Build.SUPPORTED_ABIS.firstOrNull()}"

private fun diagnosticEntries(context: Context, preview: Boolean) = listOf(
    context.getString(R.string.diag_app) to "HaRu ${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}",
    context.getString(R.string.diag_package) to BuildConfig.APPLICATION_ID,
    context.getString(R.string.diag_build) to BuildConfig.BUILD_TYPE,
    context.getString(R.string.diag_device) to "${Build.MANUFACTURER} ${Build.MODEL}",
    "Android" to "${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
    "CPU ABI" to Build.SUPPORTED_ABIS.joinToString(),
    context.getString(R.string.haru_channel) to context.getString(
        if (preview) R.string.haru_preview_channel else R.string.haru_stable,
    ),
)

@Composable
internal fun DiagnosticsScreen(back: () -> Unit) {
    val context = LocalContext.current
    val clipLabel = stringResource(R.string.diag_title)
    val prefs = app().prefs
    DiagnosticReportPage(back, load = {
        diagnosticEntries(context, prefs.getString("updateChannel", "stable") == "prerelease")
    }, copy = { text ->
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        clipboard.setPrimaryClip(ClipData.newPlainText(clipLabel, text))
    })
}

@Composable
internal fun DiagnosticReportPage(
    back: () -> Unit, load: () -> List<Pair<String, String>>, copy: (String) -> Unit,
) {
    val copied = stringResource(R.string.diag_copied)
    val failed = stringResource(R.string.haru_failed)
    val messages = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val entries = remember(LocalConfiguration.current, revision) { load() }
    Section(R.string.diag_title, back, actions = {
        IconButton({ revision++ }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.account_refresh)) }
    }) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HelpInfo(Icons.Outlined.PrivacyTip, R.string.support_privacy, stringResource(R.string.diag_privacy))
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    for ((label, value) in entries) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                            SelectionContainer {
                                Text(value, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                Button(modifier = Modifier.fillMaxWidth().padding(top = 12.dp), onClick = {
                    val result = try {
                        copy(entries.joinToString("\n") { (label, value) -> "$label: $value" })
                        copied
                    } catch (_: RuntimeException) { failed }
                    messages.currentSnackbarData?.dismiss()
                    scope.launch { messages.showSnackbar(result) }
                }) {
                    Icon(Icons.Outlined.ContentCopy, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.diag_copy))
                }
            }
            SnackbarHost(messages, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        }
    }
}

@Composable
internal fun DiagnosticLogPanel() {
    val app = app()
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf<Long?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(0) }
    fun runTask(result: Int, block: () -> Unit) {
        if (busy) return
        busy = true
        status = 0
        scope.launch {
            try {
                size = withContext(Dispatchers.IO) { block(); app.diagnostics.size() }
                status = result
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = R.string.haru_failed }
            finally { busy = false }
        }
    }
    LaunchedEffect(app) {
        try {
            size = withContext(Dispatchers.IO) { app.diagnostics.size() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = R.string.haru_failed }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) runTask(R.string.diag_saved) {
            val stream = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
            stream.use {
                it.write((diagnosticSummary() + "\n\n").toByteArray())
                app.diagnostics.export(it)
            }
        }
    }
    Text(stringResource(R.string.diag_group), style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    val measured = size
    val summary = when {
        measured != null -> stringResource(R.string.diag_size, Formatter.formatFileSize(app, measured))
        status == 0 -> stringResource(R.string.diag_reading)
        else -> null
    }
    val colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
        ListItem(colors = colors, leadingContent = { Icon(Icons.AutoMirrored.Outlined.Article, null) },
            headlineContent = { Text(stringResource(R.string.diag_local)) },
            supportingContent = { Column {
                Text(stringResource(R.string.diag_local_hint))
                if (summary != null) Text(summary)
            } })
        HorizontalDivider()
        ListItem(colors = colors, leadingContent = { Icon(Icons.Outlined.IosShare, null) },
            headlineContent = { Text(stringResource(R.string.diag_export)) },
            supportingContent = { Text(stringResource(R.string.diag_export_hint)) },
            modifier = Modifier.clickable(enabled = !busy && (measured != null || status != 0)) {
                try { export.launch("HaRu-diagnostics.txt") }
                catch (_: ActivityNotFoundException) { status = R.string.haru_failed }
            })
        HorizontalDivider()
        val canClear = !busy && (measured ?: 0) > 0
        ListItem(colors = colors, leadingContent = { Icon(Icons.Outlined.DeleteSweep, null) },
            headlineContent = { Text(stringResource(R.string.diag_clear),
                color = if (canClear) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.38f)) },
            supportingContent = { Text(stringResource(R.string.diag_clear_hint)) },
            modifier = Modifier.clickable(enabled = canClear) { confirm = true })
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (status != 0) Text(stringResource(status))
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.diag_confirm)) },
        text = { Text(stringResource(R.string.diag_clear_warning)) },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = { TextButton({
            confirm = false
            runTask(R.string.diag_cleared) { app.diagnostics.clear() }
        }) { Text(stringResource(R.string.diag_clear)) } })
}
