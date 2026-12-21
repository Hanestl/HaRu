package com.hanestl.flule34.account

import android.content.SharedPreferences
import android.os.Build
import android.view.View
import android.view.autofill.AutofillManager
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hanestl.flule34.R
import com.hanestl.flule34.SettingsSwitch
import com.hanestl.flule34.Site
import com.hanestl.flule34.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val SYSTEM_FILL = "nativeLoginSystemAutofill"

@Composable
internal fun LoginRecoveryObserver() {
    val app = app()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(app, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            for (site in Site.entries) launch {
                val gate = loginGates.getValue(site)
                val vault = LoginVault(app, site)
                // Subscribe before the initial probe so expiry during that read is not missed.
                gate.expired.onSubscription { emit(Unit) }.collect {
                    if (!vault.automatic) return@collect
                    try {
                        gate.recover {
                            val notice = withContext(Dispatchers.IO) { AccountApi(app, site).checkSavedLogin() }
                            if (notice != null) Toast.makeText(app, app.getString(notice, site.label), Toast.LENGTH_LONG).show()
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        // No sign-out, immediate retry or user-facing credentials on transient failures.
                    }
                }
            }
        }
    }
}

@Composable
internal fun LoginPrivacySettings() {
    val app = app()
    if (Build.VERSION.SDK_INT >= 26) {
        var fill by remember { mutableStateOf(app.prefs.getBoolean(SYSTEM_FILL, false)) }
        SettingsSwitch(R.string.login_privacy_fill, fill, R.string.login_privacy_fill_hint) {
            fill = it
            app.prefs.edit { putBoolean(SYSTEM_FILL, fill) }
        }
    }
    for (site in Site.entries) key(site) {
        val vault = remember { LoginVault(app, site) }
        val scope = rememberCoroutineScope()
        val gate = loginGates.getValue(site)
        var items by remember { mutableStateOf<List<SavedLogin>>(emptyList()) }
        var revision by remember { mutableLongStateOf(vault.revision) }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var removal by remember { mutableStateOf<SavedLogin?>(null) }
        val activeKey = "account_${site.name}_id"
        var active by remember { mutableStateOf(app.prefs.getString(activeKey, null)) }
        DisposableEffect(vault) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
                if (prefs === vault.prefs) revision = vault.revision
                if (prefs === app.prefs && (key == null || key == activeKey)) active = prefs.getString(activeKey, null)
            }
            vault.prefs.registerOnSharedPreferenceChangeListener(listener)
            app.prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose {
                vault.prefs.unregisterOnSharedPreferenceChangeListener(listener)
                app.prefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
        LaunchedEffect(revision) {
            try {
                items = withContext(Dispatchers.IO) { gate.manual { vault.accounts() } }
                failed = false
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) { failed = true }
        }
        fun update(action: () -> Unit) {
            if (busy) return
            busy = true
            val expected = revision
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        gate.manual {
                            check(expected == vault.revision)
                            action()
                        }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    Toast.makeText(app, R.string.haru_failed, Toast.LENGTH_SHORT).show()
                } finally { busy = false }
            }
        }
        removal?.let { account ->
            RemoveSavedLogin(account, dismiss = { removal = null }) {
                removal = null
                update { vault.remove(account.owner) }
            }
        }
        if (items.isEmpty()) {
            ListItem(headlineContent = { Text(site.label) }, supportingContent = {
                Text(stringResource(if (failed) R.string.haru_failed else R.string.privacy_login_empty))
            })
        } else {
            Text(stringResource(R.string.login_privacy_saved, site.label),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            for (item in items) key(item.owner) {
                Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(item.email.ifBlank { stringResource(R.string.login_unreadable) }, style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(if (item.remembered) R.string.login_has_secret else R.string.login_name_only),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (item.remembered && item.owner == vault.savedOwner && item.owner == active) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val label = stringResource(R.string.login_privacy_auto)
                                Text(label, Modifier.weight(1f))
                                Switch(vault.automatic, { value -> update {
                                    check(item.owner == app.prefs.getString(activeKey, null) && item.owner == vault.savedOwner)
                                    vault.setAutomatic(value)
                                } }, enabled = !busy, modifier = Modifier.semantics { contentDescription = site.label + ": " + label })
                            }
                        }
                        if (item.remembered) TextButton(onClick = { update { vault.forgetPassword(item.owner) } }, enabled = !busy) {
                            Text(stringResource(R.string.login_privacy_forget, site.label))
                        }
                        TextButton(onClick = { removal = item }, enabled = !busy) { Text(stringResource(R.string.login_remove)) }
                    }
                }
            }
        }
    }
}

// The login bottom sheet has its own Compose view. Never change the activity-wide setting.
@Composable
internal fun LoginAutofillPolicy(enabled: Boolean) {
    val view = LocalView.current
    if (Build.VERSION.SDK_INT >= 26) DisposableEffect(view, enabled) {
        val original = view.importantForAutofill
        val manager = view.context.getSystemService(AutofillManager::class.java)
        if (!enabled) {
            view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            manager?.cancel()
        }
        onDispose {
            if (!enabled) {
                manager?.cancel()
                view.importantForAutofill = original
            }
        }
    }
}

@Composable
internal fun LoginChoice(label: Int, value: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = value, enabled = enabled,
        role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    }
}
