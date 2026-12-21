package com.hanestl.flule34

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.hanestl.flule34.downloads.PUBLIC_FOLDER
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun HelpInfo(icon: ImageVector, title: Int, body: String) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun HelpAction(icon: ImageVector, title: Int, hint: Int, trailing: ImageVector, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = androidx.compose.ui.graphics.RectangleShape,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)) {
        ListItem(colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(icon, null) },
            headlineContent = { Text(stringResource(title)) },
            supportingContent = { Text(stringResource(hint)) },
            trailingContent = { Icon(trailing, null) })
    }
}

@Composable
internal fun HelpScreen(diagnostics: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HelpInfo(Icons.Outlined.AccountCircle, R.string.support_account_title, stringResource(R.string.support_account))
        HelpInfo(Icons.Outlined.Download, R.string.support_files_title,
            stringResource(R.string.support_files, "Download/$PUBLIC_FOLDER"))
        HelpInfo(Icons.Outlined.PlayCircleOutline, R.string.support_playback_title, stringResource(R.string.support_playback))
        PreferenceGroup {
            HelpAction(Icons.Outlined.BugReport, R.string.support_diagnostics, R.string.support_diagnostics_hint,
                Icons.Default.ChevronRight, diagnostics)
            PreferenceDivider()
            HelpAction(Icons.Outlined.Feedback, R.string.support_feedback, R.string.support_feedback_hint,
                Icons.AutoMirrored.Outlined.OpenInNew) {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, "https://rule34video.com/feedback/".toUri()))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, R.string.haru_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
internal fun SupportDocuments(vararg files: String) {
    val assets = LocalContext.current.assets
    val body by produceState<String?>(null, files.toList()) {
        value = withContext(Dispatchers.IO) {
            try {
                files.joinToString("\n\n") { name ->
                    assets.open("support/$name").bufferedReader().use { it.readText() }
                }
            } catch (_: IOException) { "" }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        when (val text = body) {
            null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            "" -> Text(stringResource(R.string.haru_failed))
            else -> SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
