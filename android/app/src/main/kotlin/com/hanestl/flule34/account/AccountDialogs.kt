package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hanestl.flule34.network.USER_AGENT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun accountApi(site: Site): AccountApi {
    val app = LocalContext.current.applicationContext as HaruApp
    return remember(app, site) { AccountApi(app, site) }
}

internal class Tasks(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableIntStateOf(0)
    private var retryRead: (() -> Unit)? = null
    val canRetryRead: Boolean get() = retryRead != null
    var writing by mutableStateOf(false)
        private set
    private var pendingRefresh: (suspend () -> Unit)? = null
    var refreshing by mutableStateOf(false)
        private set

    var failureMessage by mutableIntStateOf(0)
        private set

    fun launchRead(block: suspend () -> Unit) = start(true, block)
    fun launchRead(message: Int, block: suspend () -> Unit) = start(true, block, message)
    fun launchTask(block: suspend () -> Unit) = start(false, block)
    fun launchTask(message: Int, block: suspend () -> Unit) = start(false, block, message)
    fun retryOr(refresh: () -> Unit) = (retryRead ?: refresh)()

    // Transition only after the mutation has returned successfully. A retry can
    // retain this new read, never the closure which performed the mutation.
    fun readAfterWrite(message: Int, read: suspend () -> Unit) {
        check(writing)
        pendingRefresh = read
        failureMessage = message
    }

    fun launchRefresh(block: suspend () -> Unit) {
        // Never replace a mutation or its error with a queued read.
        if (writing) return
        refreshing = true
        if (busy) pendingRefresh = block else launchRead(block)
    }

    private fun start(retryable: Boolean, block: suspend () -> Unit, message: Int = 0) {
        if (busy) return
        failureMessage = message
        retryRead = null
        busy = true
        writing = !retryable
        error = 0
        scope.launch {
            try {
                var current = block
                while (true) {
                    try {
                        current()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (writing) pendingRefresh = null
                        if (pendingRefresh == null) {
                            val failed = current
                            val label = failureMessage
                            if (!writing) retryRead = { launchRead(label, failed) }
                            error = (e as? AccountError)?.label ?: R.string.account_failure
                        }
                    }
                    current = pendingRefresh ?: break
                    pendingRefresh = null
                    writing = false
                }
            } finally {
                pendingRefresh = null
                refreshing = false
                writing = false
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberTasks(): Tasks {
    val scope = rememberCoroutineScope()
    return remember(scope) { Tasks(scope) }
}

@Composable
internal fun Tasks.Status(site: Site, refresh: () -> Unit) {
    var prompt by remember { mutableIntStateOf(0) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (error != 0) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val explanation = when {
            failureMessage == 0 -> stringResource(error)
            error == R.string.account_failure -> stringResource(failureMessage)
            else -> stringResource(failureMessage) + "\n" + stringResource(error)
        }
        Text(explanation, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = {
            when (error) {
                R.string.account_required, R.string.account_verify -> prompt = error
                else -> retryOr(refresh)
            }
        }) { Text(stringResource(when (error) {
            R.string.account_required -> R.string.account_login
            R.string.account_verify -> R.string.account_verify
            else -> if (failureMessage != 0 && !canRetryRead) R.string.account_refresh else R.string.account_retry
        })) }
    }
    val close = { prompt = 0 }
    val done = {
        val verified = prompt == R.string.account_verify
        prompt = 0
        error = 0
        if (verified) retryOr(refresh) else refresh()
    }
    when (prompt) {
        R.string.account_required -> LoginDialog(site, close, done)
        R.string.account_verify -> VerificationDialog(site, close, done)
    }
}

@Composable
internal fun Tool(icon: ImageVector, label: Int, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled) { Icon(icon, stringResource(label)) }
}

@Composable
fun LoginDialog(site: Site, onDismiss: () -> Unit, onLoggedIn: () -> Unit) {
    SideEffect { startupGate.dismiss() }
    key(site) { LoginSheet(site, onDismiss, onLoggedIn) }
}

@Composable
fun VerificationDialog(site: Site, onDismiss: () -> Unit, onVerified: () -> Unit) {
    OfficialPage(site, "/", false, onDismiss, onVerified)
}

internal fun shouldCheckWebLogin(site: Site, login: Boolean, url: String): Boolean {
    if (!login) return false
    val page = url.toHttpUrlOrNull() ?: return false
    val origin = site.base.toHttpUrl()
    if (!page.isHttps || page.port != origin.port || page.host != origin.host) return false
    if (site != Site.HANIME) return page.encodedPath == "/"
    // The sign-in page itself is not a completed redirect.
    return page.pathSegments.firstOrNull() !in setOf("login", "register", "logout", "password")
}

// Only return a boolean to Android. A marker triggers normal profile verification, never authentication.
internal const val HANIME_LOGIN_MARKER = """
    (function () {
        var link = document.getElementById("user-modal-trigger");
        var name = document.getElementById("user-modal-name");
        return !!(link && name && name.textContent.trim() &&
            new RegExp("/user/[0-9]+").test(link.getAttribute("href") || ""));
    })()
"""

// WebView can finish another redirect while the previous profile check is still running.
internal class WebLoginChecks {
    class Landing(val url: String)

    var closed by mutableStateOf(false)
        private set

    fun close(callback: () -> Unit = {}) {
        if (closed) return
        closed = true
        reset()
        callback()
    }

    private var current: Landing? = null
    var form by mutableStateOf<Landing?>(null)
        private set
    var pending by mutableStateOf<Landing?>(null)
        private set

    fun reset() {
        current = null
        form = null
        pending = null
    }

    fun offer(site: Site, login: Boolean, url: String) {
        if (closed) return
        if (login && (current?.url == url || form?.url == url)) return
        val page = url.toHttpUrlOrNull()
        form = if (login && site == Site.HANIME && page?.isHanimeLogin() == true) Landing(url) else null
        current = if (shouldCheckWebLogin(site, login, url)) Landing(url) else null
        pending = current
    }

    // A history change can replace the URL without another onPageFinished.
    fun canInspectForm(source: Landing, url: String?): Boolean {
        if (source !== form || url.isNullOrBlank()) return false
        if (source.url == url) return true
        // Only an official Hanime login form can create this observation.
        offer(Site.HANIME, true, url)
        return false
    }

    fun onMarker(source: Landing, url: String?, result: String?) {
        if (!canInspectForm(source, url) || result != "true") return
        form = null
        current = source
        pending = source
    }

    fun takeIfIdle(busy: Boolean): Landing? {
        if (busy) return null
        val next = pending ?: return null
        pending = null
        return next
    }

    fun isCurrent(landing: Landing, url: String?) = current === landing && landing.url == url
}

@Composable
internal fun OfficialPageHeader(
    site: Site, login: Boolean, host: String, busy: Boolean, progress: Int,
    dismiss: () -> Unit, refresh: () -> Unit, finish: () -> Unit,
) {
    val hanimeLogin = site == Site.HANIME && login
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Tool(Icons.Default.Close, R.string.account_close, action = dismiss)
        Column(Modifier.weight(1f)) {
            if (hanimeLogin) Text(stringResource(R.string.signin_web_title), style = MaterialTheme.typography.titleMedium)
            else Text(site.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Tool(Icons.Default.Refresh, R.string.account_refresh, enabled = !busy, action = refresh)
        TextButton(enabled = !busy, onClick = finish) { Text(stringResource(R.string.account_done)) }
    }
    val bar = Modifier.fillMaxWidth().height(if (hanimeLogin) 2.dp else 4.dp)
    when {
        busy -> LinearProgressIndicator(bar)
        progress < 100 -> LinearProgressIndicator(progress = { progress / 100f }, modifier = bar)
    }
    if (hanimeLogin) {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.Info, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.websignin_hint), Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        }
    } else if (site == Site.HANIME) {
        Text(stringResource(R.string.hanime_verification_region),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// Watch for a completed sign-in without inspecting or changing any input fields.
@Composable
private fun ObserveLoginForm(web: WebView?, checks: WebLoginChecks, busy: () -> Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, checks.form, web, checks.closed) {
        val form = checks.form ?: return@LaunchedEffect
        val view = web ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive && !checks.closed && checks.form === form) {
                delay(1_000)
                if (checks.closed || checks.form !== form) break
                if (!checks.canInspectForm(form, view.url) || busy()) continue
                view.evaluateJavascript(HANIME_LOGIN_MARKER) { result ->
                    if (isActive && !checks.closed && !busy()) checks.onMarker(form, view.url, result)
                }
            }
        }
    }
}

// Offline UI fixtures replace only the browser, not the login route or dialog.
internal val LocalLoginWebContent = staticCompositionLocalOf<(@Composable (String) -> Unit)?> { null }

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun OfficialPage(
    site: Site, path: String, login: Boolean, dismiss: () -> Unit, done: () -> Unit,
    startup: Boolean = false,
) = key(site, path, login) {
    if (!startup) SideEffect { startupGate.dismiss() }
    val api = accountApi(site)
    val tasks = rememberTasks()
    val checks = remember { WebLoginChecks() }
    var web by remember { mutableStateOf<WebView?>(null) }
    val domain = site.base.toHttpUrl().host
    var host by remember { mutableStateOf(domain) }
    var progress by remember { mutableIntStateOf(0) }
    val currentDone by rememberUpdatedState(done)
    val currentDismiss by rememberUpdatedState(dismiss)
    fun finish() = checks.close(currentDone)
    fun cancel() = checks.close(currentDismiss)
    ObserveLoginForm(web, checks) { tasks.busy }
    LaunchedEffect(checks.pending, tasks.busy, checks.closed) {
        if (checks.closed) return@LaunchedEffect
        val landing = checks.takeIfIdle(tasks.busy) ?: return@LaunchedEffect
        if (!checks.isCurrent(landing, web?.url)) return@LaunchedEffect
        tasks.launchTask {
            val profile = try {
                api.profile(webLogin = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (checks.isCurrent(landing, web?.url)) throw e
                return@launchTask
            }
            if (profile != null && checks.isCurrent(landing, web?.url)) finish()
        }
    }
    Dialog(onDismissRequest = ::cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        LoginAutofillPolicy()
        Surface(Modifier.fillMaxSize()) {
            val tag = if (login) Modifier.testTag("signin-${site.name}") else Modifier
            Column(tag.safeDrawingPadding().imePadding()) {
                val content = if (login) LocalLoginWebContent.current else null
                OfficialPageHeader(site, login, host, tasks.busy || checks.closed, progress, ::cancel, { web?.reload() }) {
                    if (content != null) return@OfficialPageHeader
                    tasks.launchTask {
                        withContext(Dispatchers.IO) { CookieManager.getInstance().flush() }
                        if (login && api.profile(webLogin = true) == null) requireLogin()
                        finish()
                    }
                }
                if (tasks.error != 0) Text(stringResource(tasks.error), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
                if (content != null) {
                    content(site.base + path)
                    return@Column
                }
                AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { context ->
                    WebView(context).apply {
                        excludeFromLoginAutofill()
                        web = this
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            userAgentString = USER_AGENT
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                if (view === web) progress = newProgress.coerceIn(0, 100)
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val url = request.url
                                if (url.scheme != "https") return true
                                if (!request.isForMainFrame) return false
                                return url.host !in setOf(domain, "www.$domain", "accounts.google.com", "challenges.cloudflare.com")
                            }
                            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                if (view !== web || checks.closed) return
                                checks.reset()
                                tasks.error = 0
                                progress = 0
                                host = url.toUri().host ?: domain
                            }
                            override fun onPageFinished(view: WebView, url: String) {
                                if (view !== web || view.url != url || checks.closed) return
                                progress = 100
                                checks.offer(site, login, url)
                            }
                        }
                        loadUrl(site.base + path)
                    }
                }, onRelease = { view ->
                    checks.close()
                    web = null
                    view.stopLoading()
                    view.destroy()
                })
            }
        }
    }
}
