package com.hanestl.flule34.account

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.hanestl.flule34.BrandMark
import com.hanestl.flule34.R
import com.hanestl.flule34.Site
import com.hanestl.flule34.app
import com.hanestl.flule34.network.loadIssue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// Scoped to one open sheet. Never put credentials in a Bundle or reload them from web content.
internal class LoginDraft {
    var email by mutableStateOf("")
    var password by mutableStateOf("")
    var save by mutableStateOf(false)
    var automatic by mutableStateOf(false)
    var loaded by mutableStateOf(false)

    // A delayed Keystore read must not overwrite edits, another selection, or a dismissed form.
    var generation by mutableIntStateOf(0)
        private set
    fun edited() { generation++ }

    var maskRevision by mutableIntStateOf(0)
        private set
    fun fill(request: Int, secret: LoginSecret, recover: Boolean) {
        if (generation != request) return
        generation++
        maskRevision++
        email = secret.email
        password = secret.password
        loaded = true
        save = secret.password.isNotEmpty()
        automatic = save && recover
    }

    fun editEmail(address: String) {
        if (address == email) return
        if (loaded || password.isNotEmpty()) clear() else edited()
        email = address
    }

    fun clear() {
        edited()
        email = ""
        password = ""
        save = false
        automatic = false
        loaded = false
    }

    fun submit(missingEmail: () -> Unit, missingPassword: () -> Unit, login: (String, String) -> Unit) {
        // IME actions can arrive before the next composition. Read both fields now.
        val address = email
        val secret = password
        when {
            address.isBlank() -> missingEmail()
            secret.isEmpty() -> missingPassword()
            else -> login(address, secret)
        }
    }
}

@Composable
internal fun rememberLoginDraft(site: Site): LoginDraft {
    val draft = remember(site) { LoginDraft() }
    DisposableEffect(draft) {
        onDispose { draft.clear() }
    }
    return draft
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LoginSheet(site: Site, onDismiss: () -> Unit, onLoggedIn: () -> Unit, storage: LoginVault? = null) {
    val hanime = site == Site.HANIME
    val context = LocalContext.current
    val api = accountApi(site)
    val tasks = rememberTasks()
    val loggedIn by rememberUpdatedState(onLoggedIn)
    var webLogin by remember(site) { mutableStateOf(false) }
    val draft = rememberLoginDraft(site)
    val gate = loginGates.getValue(site)
    val app = app()
    val vault = storage ?: remember(site, app) { LoginVault(app, site) }
    val systemFill = remember(site) { app.prefs.getBoolean(SYSTEM_FILL, false) }
    val scope = rememberCoroutineScope()
    var accounts by remember(vault) { mutableStateOf<List<SavedLogin>?>(null) }
    var removal by remember(vault) { mutableStateOf<SavedLogin?>(null) }
    fun choose(item: SavedLogin?) {
        draft.clear()
        if (item == null) return
        val request = draft.generation
        draft.email = item.email
        draft.loaded = true
        scope.launch {
            val entry = readLogin(gate, vault, item.owner, context) ?: return@launch
            if (!tasks.busy && !webLogin) draft.fill(request, entry, vault.automatic && vault.savedOwner == item.owner)
        }
    }
    removal?.let { item ->
        RemoveSavedLogin(item, dismiss = { removal = null }) {
            removal = null
            if (draft.email.trim() == item.email) draft.clear()
            scope.launch {
                try {
                    accounts = withContext(Dispatchers.IO) {
                        gate.manual { vault.remove(item.owner); vault.accounts() }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.haru_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    DisposableEffect(gate) {
        gate.openForm()
        onDispose { gate.closeForm() }
    }
    LaunchedEffect(vault, draft) {
        val request = draft.generation
        val items = try {
            withContext(Dispatchers.IO) { gate.manual { vault.accounts() } }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            Toast.makeText(context, R.string.haru_failed, Toast.LENGTH_SHORT).show()
            emptyList()
        }
        accounts = items
        val first = items.firstOrNull() ?: return@LaunchedEffect
        if (first.email.isBlank() || request != 0 || draft.generation != request || webLogin ||
            tasks.busy || first.owner != vault.savedOwner) return@LaunchedEffect
        val entry = readLogin(gate, vault, first.owner, context) ?: LoginSecret(first.email, "")
        if (!webLogin && !tasks.busy && first.owner == vault.savedOwner) draft.fill(request, entry, vault.automatic)
    }
    fun openWebLogin() {
        draft.edited() // Invalidate any outstanding read before handing off the current form.
        webLogin = true
    }
    if (webLogin) {
        val verification = remember(site, draft) { draft.webVerification(site) }
        OfficialPage(site, if (hanime) "/login" else "/login/", true, {
            webLogin = false
        }, { draft.clear(); loggedIn() }, verification)
        return
    }

    fun openWebsite(path: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, (site.base + path).toUri()))
        } catch (_: ActivityNotFoundException) {
            tasks.error = R.string.signin_form_open_failed
        } catch (_: SecurityException) {
            tasks.error = R.string.signin_form_open_failed
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = null,
    ) {
        LoginForm(site, tasks.busy, tasks.error, clearError = { tasks.error = 0 },
            draft = draft, allowSystemFill = systemFill && accounts != null,
            accounts = accounts.orEmpty(), choose = ::choose, remove = { removal = it },
            modifier = Modifier.imePadding(),
            onWeb = ::openWebLogin, openWebsite = ::openWebsite,
        ) { email, password, clearPassword ->
            val save = draft.save
            val automatic = save && draft.automatic
            tasks.submitLogin(request = {
                if (!api.login(email, password, save, automatic)) {
                    Toast.makeText(context, R.string.login_privacy_save_failed, Toast.LENGTH_LONG).show()
                }
            }, onVerification = if (hanime) ::openWebLogin else null) {
                clearPassword()
                loggedIn()
            }
        }
    }
}

private suspend fun readLogin(
    gate: LoginGate, vault: LoginVault, owner: String, context: android.content.Context,
): LoginSecret? = try {
    withContext(Dispatchers.IO) { gate.manual { vault.read(owner) } }
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    Toast.makeText(context, R.string.haru_failed, Toast.LENGTH_SHORT).show()
    null
}

@Composable
internal fun RemoveSavedLogin(item: SavedLogin, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.login_remove)) },
        text = { Text(stringResource(R.string.login_remove_note, item.email.ifBlank { stringResource(R.string.login_unreadable) })) },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(R.string.login_remove)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } })
}

@Composable
private fun LoginPicker(
    accounts: List<SavedLogin>, busy: Boolean, choose: (SavedLogin?) -> Unit, remove: (SavedLogin) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = !busy) {
            Icon(Icons.Outlined.ArrowDropDown, stringResource(R.string.login_choose))
        }
        DropdownMenu(expanded && !busy, { expanded = false }, Modifier.widthIn(min = 228.dp, max = 320.dp)) {
            accounts.forEach { account ->
                DropdownMenuItem(text = {
                    Column {
                        Text(account.email.ifBlank { stringResource(R.string.login_unreadable) }, maxLines = 2)
                        Text(stringResource(if (account.remembered) R.string.login_has_secret else R.string.login_name_only),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }, onClick = {
                    expanded = false
                    if (account.email.isBlank()) remove(account) else choose(account)
                }, trailingIcon = {
                    IconButton(onClick = { expanded = false; remove(account) }) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.login_remove))
                    }
                })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text(stringResource(R.string.login_other)) },
                onClick = { expanded = false; choose(null) })
        }
    }
}

@Composable
private fun LoginHeading(site: Site) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        BrandMark(site, size = 28)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(if (site == Site.HANIME) R.string.signin_form_hanime_title else R.string.signin_form_r34_title),
            style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
    Spacer(Modifier.height(16.dp))
}

internal fun Tasks.submitLogin(
    request: suspend () -> Unit, onVerification: (() -> Unit)? = null, success: () -> Unit,
) {
    launchTask {
        try {
            request()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            val label = (failure as? AccountError)?.label ?: failure.loadIssue().messageId
            if (label == R.string.account_verify && onVerification != null) onVerification() else error = label
            return@launchTask
        }
        // A late result must not close the next sheet after dismissal or a site change.
        currentCoroutineContext().ensureActive()
        success()
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun LoginForm(
    site: Site, busy: Boolean, error: Int,
    clearError: () -> Unit, onWeb: () -> Unit, modifier: Modifier = Modifier,
    draft: LoginDraft = rememberLoginDraft(site),
    allowSystemFill: Boolean = false,
    accounts: List<SavedLogin> = emptyList(), choose: (SavedLogin?) -> Unit = {}, remove: (SavedLogin) -> Unit = {},
    openWebsite: (String) -> Unit, login: (String, String, () -> Unit) -> Unit,
) = key(site) {
    val hanime = site == Site.HANIME
    val systemFill = allowSystemFill && !draft.save && !draft.loaded
    LoginAutofillPolicy(systemFill)
    var visible by remember(draft.maskRevision) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { visible = false }
    var attempts by remember { mutableIntStateOf(0) }
    val scroll = rememberScrollState()
    val emailField = remember { BringIntoViewRequester() }
    val passwordField = remember { BringIntoViewRequester() }
    var focusedField by remember { mutableStateOf<BringIntoViewRequester?>(null) }
    fun Modifier.trackField(field: BringIntoViewRequester) = bringIntoViewRequester(field).onFocusChanged {
        if (it.isFocused) focusedField = field
        else if (focusedField === field) focusedField = null
    }
    val focus = LocalFocusManager.current
    val emailFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    val verify = !busy && error == R.string.account_verify
    val webRequired = hanime && verify
    fun openWebLogin() {
        if (busy) return
        draft.edited()
        focus.clearFocus()
        if (!hanime) draft.password = ""
        visible = false
        attempts = 0
        clearError()
        onWeb()
    }
    fun openAccountLink(path: String) {
        if (busy) return
        focus.clearFocus()
        visible = false
        clearError()
        openWebsite(path)
    }
    fun submit() {
        if (busy) return
        draft.edited()
        if (webRequired) return openWebLogin()
        if (error != 0) clearError()
        attempts++
        draft.submit({ emailFocus.requestFocus() }, { passwordFocus.requestFocus() }) { email, password ->
            focus.clearFocus()
            visible = false
            login(email, password) { draft.password = "" }
        }
    }

    val missingEmail = attempts > 0 && draft.email.isBlank()
    val missingPassword = attempts > 0 && draft.password.isEmpty()
    Column(
        modifier.testTag("signin-${site.name}").fillMaxWidth()
            .verticalScroll(scroll).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LoginHeading(site)
        val fieldColors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent, errorContainerColor = Color.Transparent,
        )
        TextField(
            colors = fieldColors,
            value = draft.email, onValueChange = {
                draft.editEmail(it)
                visible = false
                clearError()
            },
            trailingIcon = if (accounts.isEmpty()) null else {
                { LoginPicker(accounts, busy, choose = { account ->
                    visible = false
                    attempts = 0
                    clearError()
                    focus.clearFocus()
                    choose(account)
                }, remove = { account -> visible = false; remove(account) }) }
            },
            modifier = Modifier.fillMaxWidth().testTag("signin-email").trackField(emailField)
                .focusRequester(emailFocus).semantics { if (systemFill) contentType = ContentType.Username },
            label = { Text(stringResource(R.string.signin_form_email)) },
            singleLine = true, enabled = !busy, isError = missingEmail,
            supportingText = if (missingEmail) { { Text(stringResource(R.string.signin_form_need_email)) } } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
        )
        Spacer(Modifier.height(12.dp))
        TextField(
            colors = fieldColors,
            value = draft.password, onValueChange = { draft.edited(); draft.password = it; clearError() },
            modifier = Modifier.fillMaxWidth().testTag("signin-password").trackField(passwordField)
                .focusRequester(passwordFocus).semantics { if (systemFill) contentType = ContentType.Password },
            label = { Text(stringResource(R.string.signin_form_password)) },
            singleLine = true, enabled = !busy, isError = missingPassword,
            supportingText = if (missingPassword) { { Text(stringResource(R.string.signin_form_need_password)) } } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                val label = stringResource(if (visible) R.string.signin_form_hide else R.string.signin_form_show)
                TooltipBox(
                    positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                    tooltip = { PlainTooltip { Text(label) } },
                    state = rememberTooltipState(),
                    enableUserInput = !busy,
                ) {
                    IconButton(onClick = { visible = !visible }, enabled = !busy) {
                        Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, label)
                    }
                }
            },
        )
        LoginChoice(R.string.login_privacy_remember, draft.save, !busy) {
            draft.edited()
            draft.save = it
            if (!it) draft.automatic = false
        }
        if (draft.save) {
            LoginChoice(R.string.login_privacy_auto, draft.automatic, !busy) { draft.edited(); draft.automatic = it }
        }
        Text(stringResource(R.string.login_privacy_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        if (hanime && draft.email.isNotBlank() && draft.password.isNotEmpty()) {
            Text(stringResource(R.string.signin_web_fill_note), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        val feedback = remember { BringIntoViewRequester() }
        Column(Modifier.fillMaxWidth().bringIntoViewRequester(feedback)) {
            if (!busy && error != 0) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(if (verify) R.string.signin_form_verify else error),
                    Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = { submit() }, modifier = Modifier.fillMaxWidth().testTag("signin-submit"), enabled = !busy) {
                if (busy) {
                    val progress = stringResource(R.string.signin_form_busy)
                    CircularProgressIndicator(Modifier.size(20.dp).semantics {
                        contentDescription = progress
                        liveRegion = LiveRegionMode.Polite
                    }, strokeWidth = 2.dp)
                } else Text(stringResource(if (webRequired) R.string.signin_form_web else R.string.account_login))
            }
            if (!webRequired && (hanime || verify)) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = ::openWebLogin, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                    Icon(Icons.Outlined.Language, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (hanime) R.string.signin_form_web else R.string.account_verify))
                }
            }
        }
        // Once editing resumes, keyboard resizing must not scroll back to an old error.
        val target = when {
            busy -> feedback
            focusedField != null -> focusedField
            error != 0 -> feedback
            else -> null
        }
        LaunchedEffect(target, attempts, error, scroll.viewportSize) {
            if (scroll.viewportSize > 0) target?.bringIntoView()
        }
        Spacer(Modifier.height(4.dp))
        FlowRow(horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = { openAccountLink(if (hanime) "/register" else "/signup/") }, enabled = !busy) {
                Text(stringResource(R.string.signin_form_register))
            }
            if (!hanime) TextButton(onClick = { openAccountLink("/reset-password/") }, enabled = !busy) {
                Text(stringResource(R.string.signin_form_forgot))
            }
        }
    }
}
