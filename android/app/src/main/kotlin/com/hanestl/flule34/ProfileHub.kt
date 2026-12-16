package com.hanestl.flule34

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.foundation.border
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.hanestl.flule34.account.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal val Site.fullName get() = if (this == Site.R34) "Rule34Video" else "Hanime"
internal val Site.accountTitle get() = if (this == Site.R34) R.string.hub_r34_account else R.string.hub_hanime_account

@Composable
internal fun BrandMark(site: Site, selected: Boolean = true, size: Int = 24) {
    val shape = RoundedCornerShape(30)
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    val modifier = Modifier.size(size.dp).clearAndSetSemantics { }
    Surface(if (selected) modifier else modifier.border(1.2.dp, tint.copy(alpha = .6f), shape),
        shape = shape, color = if (selected) Color(0xFFE53935) else Color.Transparent) {
        Box(contentAlignment = Alignment.Center) {
            Text(if (site == Site.R34) "R" else "H", fontSize = (size * .62f).sp, lineHeight = (size * .62f).sp,
                color = if (selected) Color.White else tint.copy(alpha = .8f),
                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Bold)
        }
    }
}

internal enum class SettingsGroup(val title: Int, val icon: ImageVector) {
    Display(R.string.hub_appearance, Icons.Outlined.Palette),
    Playback(R.string.hub_playback, Icons.Outlined.PlayCircle),
    Content(R.string.hub_content, Icons.Outlined.Tune),
    Privacy(R.string.hub_privacy, Icons.Outlined.PrivacyTip),
    About(R.string.haru_about, Icons.Outlined.Info);

    val route get() = "settings/$name"
}

private val profileCardShape = RoundedCornerShape(16.dp)

@Composable
private fun profileCardColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)

internal fun siteAvatarRequest(context: android.content.Context, site: Site, url: String): ImageRequest {
    val address = url.trim()
    val image = address.toHttpUrlOrNull()
    val host = site.base.removePrefix("https://")
    val request = ImageRequest.Builder(context).data(address).crossfade(120)
    if (image != null && image.isHttps && (image.host == host || image.host.endsWith(".$host") ||
        (site == Site.HANIME && image.host == "vdownload.hembed.com"))) {
        request.httpHeaders(NetworkHeaders.Builder().set("Referer", site.base + "/").build())
    }
    return request.build()
}

@Composable
internal fun SiteAvatar(site: Site, url: String?, diameter: Int, fallback: ImageVector) {
    @Composable fun placeholder() {
        Box(Modifier.fillMaxSize().testTag("site-avatar-fallback"), contentAlignment = Alignment.Center) {
            Icon(fallback, null,
                Modifier.size((diameter * .525f).dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
    Surface(Modifier.size(diameter.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        if (url.isNullOrBlank()) placeholder()
        else {
            val context = LocalContext.current
            val request = remember(context, site, url) { siteAvatarRequest(context, site, url) }
            SubcomposeAsyncImage(model = request, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop, loading = { placeholder() }, error = { placeholder() })
        }
    }
}

@Composable
private fun HubTile(label: Int, icon: ImageVector, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = profileCardShape, colors = profileCardColors()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(icon, null)
            Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Icon(Icons.Default.ChevronRight, null)
        }
    }
}

internal class ProfileSlot(val id: String?, private val clock: () -> Long = ::accountClockMs) {
    private var nextRead = 0L
    private var latestDetails = 0L
    private var latestCount = 0L
    private var detailsAt: Long? = null
    private var countAt: Long? = null

    fun freshDetails() = detailsAt?.let { clock() - it in 0L until ACCOUNT_CACHE_MS } == true
    fun freshCount() = countAt?.let { clock() - it in 0L until ACCOUNT_CACHE_MS } == true

    fun invalidate() {
        // Preserve visible data but reject responses started before the explicit refresh.
        latestDetails = beginRead()
        latestCount = latestDetails
        detailsAt = null
        countAt = null
    }

    fun beginRead(): Long = ++nextRead

    suspend fun preload(current: () -> Boolean, load: suspend () -> Profile?) {
        if (id == null || freshDetails() || !current()) return
        val read = beginRead()
        val fresh = load()
        currentCoroutineContext().ensureActive()
        if (read == nextRead && current() && fresh?.id == id) update(fresh, read)
    }

    var member by mutableStateOf<Profile?>(null)
        private set

    private fun Profile.isPlaceholder() = this == Profile(id, id, subscriberCount = subscriberCount)

    fun hasCachedDetails(): Boolean = member?.isPlaceholder() == false

    fun update(fresh: Profile?, read: Long = beginRead()) {
        if (fresh == null || fresh.id != id || read < latestDetails) return
        // An independent count does not turn an ID-only response into a profile.
        if (fresh.isPlaceholder()) {
            if (member == null) member = fresh
            fresh.subscriberCount?.let { updateSubscriberCount(fresh.id, it, read) }
            return
        }
        latestDetails = read
        detailsAt = clock()
        // The public subscriber count can arrive separately from the member details.
        if (fresh.subscriberCount != null && read >= latestCount) {
            latestCount = read
            countAt = clock()
            member = fresh
        } else {
            member = fresh.copy(subscriberCount = member?.subscriberCount)
        }
    }

    fun updateSubscriberCount(owner: String, count: Long, read: Long = beginRead()) {
        val current = member ?: return
        if (current.id != owner || read < latestDetails || read < latestCount) return
        latestCount = read
        countAt = clock()
        member = current.copy(subscriberCount = count)
    }
}

@Composable
internal fun rememberProfileSlots(values: Map<String, *>): Map<Site, ProfileSlot> {
    val slots = mutableMapOf<Site, ProfileSlot>()
    for (site in Site.entries) {
        val id = (values["account_${site.name}_id"] as? String)?.takeIf { it.isNotBlank() }
        slots[site] = remember(site, id) { ProfileSlot(id) }
    }
    return slots
}

@Composable
internal fun ProfileHub(
    values: Map<String, *>, slots: Map<Site, ProfileSlot> = rememberProfileSlots(values),
    loadProfile: suspend (AccountApi) -> Profile? = { it.profile() },
    isCurrent: () -> Boolean = { true },
    navigate: (String) -> Unit,
) {
    var loginSite by remember { mutableStateOf<Site?>(null) }
    val currentSlots by rememberUpdatedState(slots)
    fun acceptsTap() = loginSite == null && isCurrent()
    fun openTile(route: String) { if (acceptsTap()) navigate(route) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 24.dp, 16.dp, 28.dp)) {
        for (site in Site.entries) {
            val slot = slots.getValue(site)
            val id = slot.id
            key(site, id) {
                if (id != null) {
                    val api = accountApi(site)
                    LaunchedEffect(api, slot) {
                        if (slot.freshDetails()) return@LaunchedEffect
                        val read = slot.beginRead()
                        try { slot.update(loadProfile(api), read) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* Keep the known identity when offline. */ }
                    }
                }
                AccountSummary(site, id, slot.member) {
                    // Both card clicks can arrive before the sheet intercepts input.
                    if (acceptsTap() && currentSlots[site] === slot) {
                        if (id == null) loginSite = site else navigate("account/${site.name}")
                    }
                }
                if (loginSite == site && id == null) {
                    fun close() { if (loginSite == site) loginSite = null }
                    DisposableEffect(site) { onDispose { close() } }
                    LoginDialog(site, ::close, ::close)
                }
            }
            Spacer(Modifier.height(if (site == Site.R34) 12.dp else 28.dp))
        }
        HubTile(R.string.libscope_downloads, Icons.Outlined.Downloading) { openTile("downloads") }
        for (group in SettingsGroup.entries) {
            if (group == SettingsGroup.Privacy) {
                HubTile(R.string.hub_translation, Icons.Outlined.Translate) { openTile("translations") }
            }
            HubTile(group.title, group.icon) { openTile(group.route) }
        }
    }
}

@Composable
internal fun AccountSummary(site: Site, id: String?, profile: Profile?, onClick: () -> Unit) {
    val name = site.fullName
    val current = profile?.takeIf { id != null && it.id == id }
    Card(onClick = onClick, shape = profileCardShape, colors = profileCardColors(),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("profile-${site.name}")
        .semantics { contentDescription = name }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically) {
            SiteAvatar(site, current?.avatar, 72, if (id == null) Icons.Outlined.PersonOutline else Icons.Default.Person)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                val title = if (id == null) stringResource(R.string.hub_signed_out)
                    else current?.name?.takeUnless { it.isBlank() || it == id } ?: stringResource(site.accountTitle)
                Text(title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                val subtitle = if (id != null) stringResource(R.string.hub_user_id, id)
                    else stringResource(if (site == Site.R34) R.string.hub_r34_sync else R.string.hub_hanime_sync)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            BrandMark(site, size = 26)
        }
    }
}

@Composable
private fun SignedOutProfile(site: Site) {
    val hanime = site == Site.HANIME
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Outlined.PersonOff, null, Modifier.size(52.dp))
            Spacer(Modifier.height(16.dp))
            Text(stringResource(if (hanime) R.string.hub_hanime_inactive else R.string.hub_r34_inactive),
                style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(if (hanime) R.string.hub_hanime_inactive_hint else R.string.hub_r34_inactive_hint),
                textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun ProfileDetails(site: Site, slot: ProfileSlot, back: () -> Unit) {
    var leaving by remember(site) { mutableStateOf(false) }
    val id = slot.id
    if (id == null) {
        if (leaving) LaunchedEffect(Unit) { back() } else SignedOutProfile(site)
        return
    }
    key(site, id) {
        val api = accountApi(site)
        val publicApi = app().api
        val tasks = rememberTasks()
        var page by remember { mutableStateOf<String?>(null) }
        var logout by remember { mutableStateOf(false) }
        var pulling by remember { mutableStateOf(false) }
        var reading by remember { mutableStateOf(true) }
        var background by remember { mutableStateOf(slot.hasCachedDetails()) }
        fun load() {
            if (slot.freshDetails() && (site != Site.HANIME || slot.freshCount())) return
            tasks.launchRead {
                try {
                    reading = true
                    val read = slot.beginRead()
                    if (!slot.freshDetails()) {
                        val fresh = api.profile()?.takeIf { it.id == id }
                        slot.update(requireNotNull(fresh), read)
                    }
                    if (site == Site.HANIME && !slot.freshCount()) {
                        try {
                            val count = publicApi.hanimeSubscribers(id)
                            if (count != null) slot.updateSubscriberCount(id, count, read)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: java.io.IOException) {
                            // Public statistics are optional; keep the confirmed account details.
                        }
                    }
                } finally { pulling = false }
            }
        }
        val refresh = {
            slot.invalidate()
            load()
        }
        LaunchedEffect(slot) { load() }
        var editing by remember { mutableStateOf(false) }
        var changingPassword by remember { mutableStateOf(false) }
        val passwordUpdated = stringResource(R.string.hub_password_updated)
        val notices = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val updated = stringResource(R.string.hub_profile_updated)
        var uploading by remember { mutableStateOf(false) }
        var pickerOwner by rememberSaveable { mutableStateOf<String?>(null) }
        val avatarUpdated = stringResource(R.string.hub_avatar_updated)
        val avatarFailure = stringResource(R.string.hub_avatar_failed)
        val resources = LocalResources.current
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val owner = pickerOwner
            pickerOwner = null
            if (uri != null && owner == id && site == Site.HANIME && !uploading) {
                uploading = true
                scope.launch {
                    val message = try {
                        api.updateAvatar(id, uri)
                        refresh()
                        avatarUpdated
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AccountError) {
                        if (e.label == R.string.account_failure) avatarFailure else resources.getString(e.label)
                    } catch (_: Exception) {
                        avatarFailure
                    } finally {
                        uploading = false
                    }
                    notices.showSnackbar(message)
                }
            }
        }
        val chooseAvatar = {
            if (site == Site.HANIME && !uploading && pickerOwner == null) {
                pickerOwner = id
                try {
                    picker.launch(arrayOf("image/jpeg", "image/png", "image/webp"))
                } catch (_: android.content.ActivityNotFoundException) {
                    pickerOwner = null
                    scope.launch { notices.showSnackbar(avatarFailure) }
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            ProfileDetailBody(site, id, slot.member, pulling, tasks.busy || uploading,
                onRefresh = {
                    if (!tasks.busy && !uploading) {
                        background = false
                        pulling = true
                        refresh()
                    }
                },
                open = { page = it }, onLogout = { logout = true }, onEdit = { editing = true },
                onAvatar = chooseAvatar, onPassword = { changingPassword = true }) {
                if (uploading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (!pulling) ProfileLoadStatus(site, tasks, reading, background, refresh)
            }
            SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
        }
        if (changingPassword && site == Site.HANIME) HanimePasswordDialog(
            submit = { current, replacement -> api.changeHanimePassword(id, current, replacement) },
            dismiss = { changingPassword = false }, updated = {
                changingPassword = false
                scope.launch { notices.showSnackbar(passwordUpdated) }
            })
        if (editing && site == Site.HANIME) HanimeProfileEditor(
            load = { api.loadProfileEdit(id) }, save = { api.saveProfileEdit(id, it) },
            dismiss = { editing = false }, saved = {
                editing = false
                refresh()
                scope.launch { notices.showSnackbar(updated) }
            })
        page?.let { path ->
            val close = { page = null; background = false; refresh() }
            OfficialPage(site, path, false, close, close)
        }
        if (logout) ProfileLogoutDialog(site, { logout = false }) {
            logout = false
            tasks.launchTask {
                reading = false
                leaving = true
                try {
                    api.logout()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    leaving = false
                    throw error
                }
            }
        }
    }
}

@Composable
internal fun HanimePasswordDialog(
    submit: suspend (String, String) -> Unit, dismiss: () -> Unit, updated: () -> Unit,
) {
    var current by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    fun clear() { current = ""; replacement = ""; confirmation = "" }
    fun cancel() { if (!saving) { clear(); dismiss() } }
    @Composable fun field(label: Int, value: String, last: Boolean = false, change: (String) -> Unit) {
        OutlinedTextField(value, { change(it); error = 0 }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(label)) }, singleLine = true, enabled = !saving,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
                imeAction = if (last) ImeAction.Done else ImeAction.Next),
            visualTransformation = PasswordVisualTransformation())
    }
    AlertDialog(onDismissRequest = ::cancel,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.hub_password)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                field(R.string.hub_password_current, current) { current = it }
                field(R.string.hub_password_new, replacement) { replacement = it }
                field(R.string.hub_password_repeat, confirmation, last = true) { confirmation = it }
                if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        dismissButton = { TextButton(onClick = ::cancel, enabled = !saving) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            Button(enabled = !saving && current.isNotEmpty(), onClick = {
                if (saving) return@Button
                error = passwordChangeError(replacement.length, replacement == confirmation)
                if (error != 0) return@Button
                saving = true
                scope.launch {
                    try {
                        submit(current, replacement)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = when ((e as? AccountError)?.label) {
                            R.string.account_required -> R.string.account_required
                            R.string.account_verify -> R.string.account_verify
                            else -> R.string.hub_password_failed
                        }
                        saving = false
                        return@launch
                    } finally { clear() }
                    updated()
                }
            }) { Text(stringResource(R.string.hub_password_apply)) }
        })
}

@Composable
internal fun HanimeProfileEditor(
    load: suspend () -> ProfileEdit, save: suspend (ProfileEdit) -> Unit, dismiss: () -> Unit, saved: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attempt) {
        failure = 0
        try {
            val initial = load()
            name = initial.name
            email = initial.email
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = (e as? AccountError)?.label ?: R.string.account_failure
        }
    }
    AlertDialog(onDismissRequest = { if (!saving) dismiss() },
        title = { Text(stringResource(R.string.hub_edit_account)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (loaded) {
                    OutlinedTextField(name, { if (it.length <= 100) name = it }, Modifier.fillMaxWidth(),
                        enabled = !saving, singleLine = true, label = { Text(stringResource(R.string.hub_display_name)) },
                        supportingText = { Text("${name.length}/100") })
                    OutlinedTextField(email, { email = it }, Modifier.fillMaxWidth(), enabled = !saving, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        label = { Text(stringResource(R.string.hub_profile_email)) })
                }
                if ((!loaded && failure == 0) || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failure != 0) Text(stringResource(failure), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            if (!loaded) {
                if (failure != 0) TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.account_retry)) }
            } else {
                val edit = ProfileEdit(name, email)
                Button(enabled = edit.valid && !saving, onClick = {
                    if (!saving && edit.valid) {
                        saving = true
                        failure = 0
                        scope.launch {
                            try {
                                save(edit)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failure = (e as? AccountError)?.label ?: R.string.account_failure
                                saving = false
                                return@launch
                            }
                            saved()
                        }
                    }
                }) { Text(stringResource(R.string.account_save)) }
            }
        })
}

@Composable
internal fun ProfileLoadStatus(
    site: Site, tasks: Tasks, reading: Boolean, background: Boolean = false, refresh: () -> Unit,
) {
    if (background && reading && (tasks.busy || tasks.error == R.string.account_failure)) return
    if (reading && tasks.error == R.string.account_failure) {
        TextButton(onClick = { tasks.retryOr(refresh) }, modifier = Modifier.padding(top = 8.dp)) {
            Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.hub_profile_retry))
        }
    } else {
        tasks.Status(site, refresh)
    }
}

@Composable
internal fun ProfileLogoutDialog(site: Site, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.hub_logout_title, site.fullName)) },
        text = { Text(stringResource(R.string.hub_logout_hint, site.fullName)) },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = { Button(onClick = confirm) { Text(stringResource(R.string.hub_logout_action)) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileDetailBody(
    site: Site, id: String, profile: Profile?, refreshing: Boolean, busy: Boolean,
    onRefresh: () -> Unit, open: (String) -> Unit, onLogout: () -> Unit,
    onEdit: () -> Unit = { open("/user/$id/edit") }, onAvatar: () -> Unit = { open("/user/$id/edit") },
    onPassword: () -> Unit = { open("/user/$id/edit") },
    status: @Composable () -> Unit,
) {
    val member = profile?.takeIf { it.id == id }
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Card(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = profileCardShape, colors = profileCardColors()) {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    SiteAvatar(site, member?.avatar, 76, Icons.Default.Person)
                    Spacer(Modifier.height(14.dp))
                    val name = member?.name?.takeUnless { it.isBlank() || it == id }
                    Text(name ?: stringResource(site.accountTitle),
                        style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(6.dp))
                    SelectionContainer { Text(stringResource(R.string.hub_user_id, id)) }
                    val subscriberLabel = if (site == Site.HANIME) {
                        member?.subscriberCount?.let { stringResource(R.string.hub_hanime_subscribers, it.toString()) }
                    } else member?.subscribers?.takeIf { it.isNotBlank() }
                    subscriberLabel?.let { count ->
                        Spacer(Modifier.height(4.dp))
                        Text(count, style = MaterialTheme.typography.bodySmall)
                    }
                    if (busy && !refreshing) Spacer(Modifier.height(12.dp))
                    status()
                }
            }
            @Composable fun link(title: Int, hint: Int, icon: ImageVector, path: String?) {
                Card(onClick = { if (path == null) onEdit() else open(path) }, enabled = path != null || !busy,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    shape = profileCardShape, colors = profileCardColors()) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Icon(icon, null)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(if (path == null) Icons.Default.ChevronRight else Icons.AutoMirrored.Outlined.OpenInNew, null)
                    }
                }
            }
            if (site == Site.HANIME) {
                link(R.string.hub_edit_account, R.string.hub_hanime_edit, Icons.Outlined.ManageAccounts, null)
                @Composable fun action(title: Int, icon: ImageVector, click: () -> Unit) {
                    Card(onClick = click, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        shape = profileCardShape, colors = profileCardColors()) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(icon, null)
                            Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Icon(Icons.Default.ChevronRight, null)
                        }
                    }
                }
                action(R.string.hub_avatar_change, Icons.Outlined.Image, onAvatar)
                action(R.string.hub_password, Icons.Outlined.Password, onPassword)
                link(R.string.hub_public_page, R.string.hub_hanime_public, Icons.Outlined.PersonOutline, "/user/$id")
            } else {
                link(R.string.hub_public_page, R.string.hub_r34_public, Icons.Outlined.PersonOutline, "/members/$id/")
                link(R.string.hub_edit, R.string.hub_edit_hint, Icons.Outlined.Edit, "/edit-profile/")
                link(R.string.hub_email, R.string.hub_email_hint, Icons.Outlined.AlternateEmail, "/change-email/")
                link(R.string.hub_password, R.string.hub_password_hint, Icons.Outlined.Password, "/change-password/")
                link(R.string.hub_uploads, R.string.hub_uploads_hint, Icons.Outlined.VideoLibrary, "/my/videos/")
                link(R.string.hub_messages, R.string.hub_messages_hint, Icons.Outlined.MailOutline, "/my/messages/")
            }
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(onLogout, Modifier.fillMaxWidth(), enabled = !busy) {
                Icon(Icons.AutoMirrored.Outlined.Logout, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.account_logout))
            }
        }
    }
}
