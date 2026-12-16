package com.hanestl.flule34.account

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import com.hanestl.flule34.network.loadIssue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Scoped to one open sheet, never saved in a Bundle or shared with the WebView.
internal class LoginDraft {
    var email by mutableStateOf("")
    var password by mutableStateOf("")

    fun clear() {
        email = ""
        password = ""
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
internal fun LoginSheet(site: Site, onDismiss: () -> Unit, onLoggedIn: () -> Unit) {
    val hanime = site == Site.HANIME
    val context = LocalContext.current
    val api = accountApi(site)
    val tasks = rememberTasks()
    val loggedIn by rememberUpdatedState(onLoggedIn)
    var webLogin by remember(site) { mutableStateOf(false) }
    var showForm by remember(site) { mutableStateOf(!hanime) }
    val draft = rememberLoginDraft(site)
    if (webLogin) {
        OfficialPage(site, if (hanime) "/login" else "/login/", true, { webLogin = false }, onLoggedIn)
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
        if (!showForm) {
            HanimeLoginOptions(tasks.busy, tasks.error, onWeb = { webLogin = true },
                onRegister = { openWebsite("/register") },
                onContinue = {
                    tasks.launchTask {
                        val native = api.canUseNativeLogin()
                        currentCoroutineContext().ensureActive()
                        if (native) showForm = true else webLogin = true
                    }
                },
            )
            return@ModalBottomSheet
        }
        LoginForm(site, tasks.busy, tasks.error, clearError = { tasks.error = 0 },
            draft = draft,
            modifier = Modifier.imePadding(),
            onWeb = { webLogin = true }, openWebsite = ::openWebsite,
        ) { email, password, clearPassword ->
            tasks.submitLogin(request = { api.login(email, password) }) {
                clearPassword()
                loggedIn()
            }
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

@Composable
private fun HanimeLoginOptions(
    busy: Boolean, error: Int, onWeb: () -> Unit, onRegister: () -> Unit, onContinue: () -> Unit,
) {
    Column(
        Modifier.testTag("signin-HANIME").fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LoginHeading(Site.HANIME)
        Text(stringResource(R.string.signin_web_hint), style = MaterialTheme.typography.bodyMedium)
        if (error != 0) {
            Spacer(Modifier.height(12.dp))
            Text(stringResource(error), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(24.dp))
        Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().testTag("signin-submit"), enabled = !busy) {
            Text(stringResource(if (busy) R.string.signin_form_busy else R.string.account_login))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onWeb, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
            Icon(Icons.Outlined.Language, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.signin_form_web))
        }
        TextButton(onClick = onRegister, enabled = !busy) { Text(stringResource(R.string.signin_form_register)) }
    }
}

internal fun Tasks.submitLogin(request: suspend () -> Unit, success: () -> Unit) {
    launchTask {
        try {
            request()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            error = (failure as? AccountError)?.label ?: failure.loadIssue().messageId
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
    openWebsite: (String) -> Unit, login: (String, String, () -> Unit) -> Unit,
) = key(site) {
    val hanime = site == Site.HANIME
    var visible by remember { mutableStateOf(false) }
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
            value = draft.email, onValueChange = { draft.email = it; clearError() },
            modifier = Modifier.fillMaxWidth().testTag("signin-email").trackField(emailField)
                .focusRequester(emailFocus).semantics { contentType = ContentType.Username },
            label = { Text(stringResource(R.string.signin_form_email)) },
            singleLine = true, enabled = !busy, isError = missingEmail,
            supportingText = if (missingEmail) { { Text(stringResource(R.string.signin_form_need_email)) } } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
        )
        Spacer(Modifier.height(12.dp))
        TextField(
            colors = fieldColors,
            value = draft.password, onValueChange = { draft.password = it; clearError() },
            modifier = Modifier.fillMaxWidth().testTag("signin-password").trackField(passwordField)
                .focusRequester(passwordFocus).semantics { contentType = ContentType.Password },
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
