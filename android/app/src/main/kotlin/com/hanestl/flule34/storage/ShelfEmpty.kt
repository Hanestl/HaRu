package com.hanestl.flule34.storage

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.hanestl.flule34.PRIVATE_MODE
import com.hanestl.flule34.R
import com.hanestl.flule34.SAVE_VISITS
import com.hanestl.flule34.SettingsSlice
import com.hanestl.flule34.rememberPreferenceValues

@Composable
internal fun ShelfEmpty(
    icon: ImageVector, title: Int, hint: Int? = null, action: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Overview and pagination footers already belong to a scrolling list.
        val scroll = if (constraints.hasBoundedHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier
        Column(Modifier.widthIn(max = 388.dp).fillMaxWidth().then(scroll).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (hint != null) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            if (action != null) {
                Spacer(Modifier.height(20.dp))
                action()
            }
        }
    }
}

private val visitSettings = SettingsSlice(flags = setOf(SAVE_VISITS, PRIVATE_MODE))

@Composable
internal fun EmptyHistory(prefs: SharedPreferences) {
    val values = rememberPreferenceValues(prefs, visitSettings)
    when {
        values[PRIVATE_MODE] == true -> ShelfEmpty(Icons.Outlined.VisibilityOff,
            R.string.empty_history_private, R.string.empty_history_private_hint)
        values[SAVE_VISITS] == true -> ShelfEmpty(Icons.Outlined.History,
            R.string.local_shelf_empty_browse, R.string.empty_history_on_hint)
        else -> ShelfEmpty(Icons.Outlined.History, R.string.local_shelf_empty_browse, R.string.empty_history_off_hint) {
            Button(onClick = {
                if (!prefs.getBoolean(PRIVATE_MODE, false)) prefs.edit { putBoolean(SAVE_VISITS, true) }
            }) { Text(stringResource(R.string.empty_history_enable), textAlign = TextAlign.Center) }
        }
    }
}

@Composable
internal fun NoMatches(title: Int, clear: () -> Unit) {
    ShelfEmpty(Icons.Outlined.Search, title) {
        FilledTonalButton(onClick = clear) { Text(stringResource(R.string.empty_clear_filters), textAlign = TextAlign.Center) }
    }
}

@Composable
internal fun Retry(reload: () -> Unit) {
    ShelfEmpty(Icons.Outlined.ErrorOutline, R.string.empty_load_failed) {
        FilledTonalButton(onClick = reload) { Text(stringResource(R.string.storage_retry), textAlign = TextAlign.Center) }
    }
}
