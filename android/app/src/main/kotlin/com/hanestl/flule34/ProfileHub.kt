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
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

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

internal fun siteAvatarRequest(
    context: android.content.Context, site: Site, url: String, cacheOnDisk: Boolean = true,
    photoVersion: Long = 0L, profileOwner: String? = null,
): ImageRequest {
    val address = url.trim()
    val image = address.toHttpUrlOrNull()
    val host = site.base.removePrefix("https://")
    val request = ImageRequest.Builder(context).data(address).crossfade(if (profileOwner == null) 120 else 0)
    if (profileOwner != null) {
        if (cacheOnDisk && publicProfileAvatar(site, address)) {
            val key = profileImageKey(site, profileOwner, address, photoVersion)
            request.memoryCacheKey(key).diskCacheKey(key)
        } else {
            request.memoryCachePolicy(coil3.request.CachePolicy.DISABLED)
                .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
        }
    } else if (!cacheOnDisk) request.diskCachePolicy(coil3.request.CachePolicy.DISABLED)
    else if (photoVersion != 0L) {
        val key = "profile:${site.name}:$photoVersion:$address"
        request.memoryCacheKey(key).diskCacheKey(key)
    }
    if (image != null && image.isHttps && (image.host == host || image.host.endsWith(".$host") ||
        (site == Site.HANIME && image.host == "vdownload.hembed.com"))) {
        request.httpHeaders(NetworkHeaders.Builder().set("Referer", site.base + "/").build())
    }
    return request.build()
}

internal fun profileImageKey(site: Site, owner: String, url: String, version: Long): String {
    val identity = "${site.name}:$owner:$version:$url"
    return "profile:" + java.security.MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray()).toHexString()
}

@Composable
internal fun SiteAvatar(
    site: Site, url: String?, diameter: Int, fallback: ImageVector,
    cacheOnDisk: Boolean = true, photoVersion: Long = 0L, onImageError: (() -> Unit)? = null,
    profileOwner: String? = null,
) {
    @Composable fun placeholder() {
        Box(Modifier.fillMaxSize().testTag("site-avatar-fallback"), contentAlignment = Alignment.Center) {
            Icon(fallback, null,
                Modifier.size((diameter * .525f).dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
    Surface(Modifier.size(diameter.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        if (site == Site.HANIME && profileOwner != null && cacheOnDisk &&
            (url.isNullOrBlank() || hanimeMediaAvatar(url))) {
            val cache = app().profileSnapshots.avatars
            val saved = cache.current(profileOwner)
            var shown by remember(profileOwner, url, photoVersion, cache.revision) {
                mutableStateOf<android.graphics.Bitmap?>(null)
            }
            LaunchedEffect(profileOwner, url, photoVersion) {
                if (!url.isNullOrBlank()) shown = cache.refresh(profileOwner, url, photoVersion)
            }
            val image = saved ?: shown
            if (image == null) placeholder()
            else Image(image.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize().testTag("profile-avatar-image"), contentScale = ContentScale.Crop)
        } else if (url.isNullOrBlank()) placeholder()
        else {
            val context = LocalContext.current
            val request = remember(context, site, url, cacheOnDisk, photoVersion, profileOwner) {
                siteAvatarRequest(context, site, url, cacheOnDisk, photoVersion, profileOwner)
            }
            SubcomposeAsyncImage(model = request, contentDescription = null, modifier = Modifier.fillMaxSize(),
                onError = { onImageError?.invoke() },
                contentScale = ContentScale.Crop, loading = { placeholder() }, error = { placeholder() })
        }
    }
}

internal class ProfileSlot(
    val id: String?, cached: ProfileSummary? = null,
    val cacheAvatar: Boolean = true,
    refreshAvatar: Boolean = false,
    private val publish: (Profile, Long) -> Unit = { _, _ -> },
    private val wall: () -> Long = System::currentTimeMillis,
    private val validOwner: () -> Boolean = { true },
    private val clock: () -> Long = ::accountClockMs,
) {
    // A cold-start summary is sufficient for the hub, but never for detailed statistics.
    private var summaryAt: Long? = cached?.checked?.takeUnless { refreshAvatar }
    var photoVersion by mutableLongStateOf(cached?.photoVersion ?: 0L)
        private set
    fun freshSummary() = summaryAt?.let { wall() - it in 0L until PROFILE_SUMMARY_MS } == true
    fun photoChanged() {
        photoVersion = maxOf(wall(), photoVersion + 1L)
        member?.let { publish(it, photoVersion) }
        invalidate()
    }

    fun renamed(name: String) {
        val owner = id ?: return
        invalidate()
        update((member ?: Profile(owner, owner)).copy(name = name.trim()))
    }

    private var nextRead = 0L
    private var latestDetails = 0L
    private var latestCount = 0L
    private var detailsAt: Long? = null
    private var countAt: Long? = null

    fun freshDetails() = detailsAt?.let { clock() - it in 0L until ACCOUNT_CACHE_MS } == true
    fun freshCount() = countAt?.let { clock() - it in 0L until ACCOUNT_CACHE_MS } == true

    fun invalidate() {
        // Preserve visible data but reject responses started before the explicit refresh.
        generation++
        val waiting = pending
        pending = null
        waiting?.complete(Unit)
        latestDetails = beginRead()
        latestCount = latestDetails
        summaryAt = null
        detailsAt = null
        countAt = null
    }

    internal val readRevision get() = nextRead
    fun beginRead(): Long = ++nextRead

    // A warm nickname is independent of the two-minute detail and public count snapshots.
    fun ready(site: Site) = freshSummary() && freshDetails() && (site != Site.HANIME || freshCount())
    fun refreshIn(site: Site): Long {
        fun remaining(at: Long?): Long = at?.let { clock() - it }
            ?.takeIf { it in 0L until ACCOUNT_CACHE_MS }?.let { ACCOUNT_CACHE_MS - it } ?: 0L
        val details = remaining(detailsAt)
        return if (site == Site.HANIME) minOf(details, remaining(countAt)) else details
    }

    // The UI and the idle worker access this slot on Main. Never share a pending read
    // across edits, account generations or window cancellation. Waiters retry on failure.
    private var pending: CompletableDeferred<Unit>? = null
    private var generation = 0L
    val warmKey = Any()

    suspend fun preload(current: () -> Boolean, subscribers: (suspend (String) -> Long?)? = null,
                        load: suspend () -> Profile?) {
        if (pending != null) return
        readProfile(false, current, subscribers, load)
    }

    suspend fun readProfile(
        summaryOnly: Boolean, current: () -> Boolean = { true },
        subscribers: (suspend (String) -> Long?)? = null, load: suspend () -> Profile?,
    ) {
        val owner = id ?: return
        val expected = generation
        fun needsMember() = !freshSummary() || (!summaryOnly && !freshDetails())
        fun needed() = needsMember() || subscribers != null && !freshCount()
        if (!validOwner() || !current() || !needed()) return
        pending?.let { withTimeoutOrNull(3_000L) { it.await() } }
        currentCoroutineContext().ensureActive()
        if (generation != expected || !validOwner() || !current() || !needed()) return
        val completion = CompletableDeferred<Unit>()
        pending = completion
        val read = beginRead()
        fun valid() = read == nextRead && validOwner() && current() && pending === completion
        try {
            if (needsMember()) {
                val fresh = load()
                currentCoroutineContext().ensureActive()
                if (!valid() || fresh?.id != owner) return
                update(fresh, read)
            }
            if (subscribers != null && !freshCount() && valid()) {
                val count = subscribers(owner)
                currentCoroutineContext().ensureActive()
                if (count != null && valid()) updateSubscriberCount(owner, count, read)
            }
        } finally {
            if (pending === completion) pending = null
            completion.complete(Unit)
        }
    }

    var member by mutableStateOf(if (id != null && cached != null) Profile(id, cached.name, cached.avatar) else null)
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
        val known = member
        val merged = if ((fresh.name == id || fresh.name.isBlank()) && known != null)
            fresh.copy(name = known.name, avatar = fresh.avatar.ifBlank { known.avatar }) else fresh
        // A partial response may carry counters but must not make a stale nickname fresh.
        if (fresh.name.isNotBlank() && fresh.name != id) {
            summaryAt = wall()
            publish(merged, photoVersion)
        }
        // The public subscriber count can arrive separately from the member details.
        if (fresh.subscriberCount != null && read >= latestCount) {
            latestCount = read
            countAt = clock()
            member = merged
        } else {
            member = merged.copy(subscriberCount = known?.subscriberCount)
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
internal fun rememberProfileSlots(
    values: Map<String, *>, snapshots: ProfileSnapshots = app().profileSnapshots,
): Map<Site, ProfileSlot> {
    val slots = mutableMapOf<Site, ProfileSlot>()
    val privateMode = values[PRIVATE_MODE] == true
    for (site in Site.entries) {
        val id = (values["account_${site.name}_id"] as? String)?.takeIf { it.isNotBlank() }
        val generation = snapshots.revision(site)
        val avatarRevision = if (site == Site.HANIME) snapshots.avatars.revision else 0
        slots[site] = remember(site, id, generation, privateMode, snapshots, avatarRevision) {
            val cached = if (privateMode || id == null) null else snapshots.summary(site, id)
            // The cached name may outlive the corresponding thumbnail. A private image URL
            // is never in the summary, so request a fresh profile only when the pixels are missing.
            val missing = site == Site.HANIME && id != null && !privateMode &&
                cached?.avatar.isNullOrBlank() && !snapshots.avatars.fresh(id)
            ProfileSlot(id, cached, cacheAvatar = !privateMode, refreshAvatar = missing, publish = { profile, version ->
                if (!privateMode) snapshots.publish(site, generation, profile, version)
            }, validOwner = {
                snapshots.revision(site) == generation
            })
        }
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        PreferenceGroup(R.string.prefs_accounts) {
            for (site in Site.entries) {
                if (site != Site.entries.first()) PreferenceDivider()
                val slot = slots.getValue(site)
                val id = slot.id
                key(site, id) {
                    if (id != null) {
                        val api = accountApi(site)
                        LaunchedEffect(api, slot) {
                            try { slot.readProfile(summaryOnly = true) { loadProfile(api) } }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { /* Keep the known identity when offline. */ }
                        }
                    }
                    AccountSummary(site, id, slot.member, slot.photoVersion, slot.cacheAvatar) {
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
            }
        }
        PreferenceGroup(R.string.prefs_app) {
            for (group in listOf(SettingsGroup.Display, SettingsGroup.Playback, SettingsGroup.Content)) {
                PreferenceAction(stringResource(group.title), group.icon) { openTile(group.route) }
                PreferenceDivider()
            }
            PreferenceAction(stringResource(R.string.downloads_settings), Icons.Outlined.Downloading) { openTile("download-settings") }
            PreferenceDivider()
            PreferenceAction(stringResource(R.string.hub_translation), Icons.Outlined.Translate) { openTile("translations") }
        }
        PreferenceGroup(R.string.prefs_other) {
            PreferenceAction(stringResource(SettingsGroup.Privacy.title), SettingsGroup.Privacy.icon) {
                openTile(SettingsGroup.Privacy.route)
            }
            PreferenceDivider()
            PreferenceAction(stringResource(SettingsGroup.About.title), SettingsGroup.About.icon, BuildConfig.VERSION_NAME) {
                openTile(SettingsGroup.About.route)
            }
        }
    }
}

@Composable
internal fun AccountSummary(site: Site, id: String?, profile: Profile?, photoVersion: Long = 0L,
                            cacheAvatar: Boolean = true, onClick: () -> Unit) {
    val name = site.fullName
    val current = profile?.takeIf { id != null && it.id == id }
    Surface(onClick = onClick, color = Color.Transparent,
        modifier = Modifier.fillMaxWidth().testTag("profile-${site.name}")
            .semantics { contentDescription = name }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            SiteAvatar(site, current?.avatar, 48, if (id == null) Icons.Outlined.PersonOutline else Icons.Default.Person,
                cacheOnDisk = cacheAvatar, photoVersion = photoVersion, profileOwner = id)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val title = if (id == null) stringResource(R.string.hub_signed_out)
                    else current?.name?.takeUnless { it.isBlank() || it == id } ?: stringResource(site.accountTitle)
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                val subtitle = if (id != null) stringResource(R.string.hub_user_id, id)
                    else stringResource(if (site == Site.R34) R.string.hub_r34_sync else R.string.hub_hanime_sync)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            BrandMark(site, size = 24)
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
internal fun ProfileDetails(
    site: Site, slot: ProfileSlot,
    readMember: suspend (AccountApi) -> Profile? = { it.profile() },
    back: () -> Unit,
) {
    var leaving by remember(site) { mutableStateOf(false) }
    val id = slot.id
    if (id == null) {
        if (leaving) LaunchedEffect(Unit) { back() } else SignedOutProfile(site)
        return
    }
    key(site, slot) {
        val api = accountApi(site)
        val publicApi = app().api
        val tasks = rememberTasks()
        val writes = rememberTasks()
        var page by remember { mutableStateOf<String?>(null) }
        var logout by remember { mutableStateOf(false) }
        var pendingLogout by remember { mutableStateOf<AccountSession.Token?>(null) }
        var pulling by remember { mutableStateOf(false) }
        var reading by remember { mutableStateOf(true) }
        var background by remember { mutableStateOf(slot.hasCachedDetails()) }
        fun load() {
            if (slot.ready(site)) return
            tasks.launchRead {
                try {
                    reading = true
                    val subscribers: (suspend (String) -> Long?)? = if (site == Site.HANIME) {
                        { owner ->
                            try { publicApi.hanimeSubscribers(owner) }
                            catch (e: java.io.IOException) { null } // Optional public count.
                        }
                    } else null
                    slot.readProfile(summaryOnly = false, subscribers = subscribers) {
                        requireNotNull(readMember(api)?.takeIf { it.id == id })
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
                        slot.photoChanged()
                        load()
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
            ProfileDetailBody(site, id, slot.member, pulling, writes.busy || uploading,
                photoVersion = slot.photoVersion, cacheAvatar = slot.cacheAvatar,
                onRefresh = {
                    if (!tasks.busy && !writes.busy && !uploading) {
                        background = false
                        pulling = true
                        refresh()
                    }
                },
                open = { page = it }, onLogout = { logout = true }, onEdit = { editing = true },
                onAvatar = chooseAvatar, onPassword = { changingPassword = true }) {
                if (uploading) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (!reading) writes.Status(site, refresh)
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
            load = { api.loadProfileEdit(id) }, save = { edit ->
                api.saveProfileEdit(id, edit)
                slot.renamed(edit.name)
            },
            dismiss = { editing = false }, saved = {
                editing = false
                refresh()
                scope.launch { notices.showSnackbar(updated) }
            })
        page?.let { path ->
            val close = { page = null; background = false; refresh() }
            OfficialPage(site, path, false, close, close)
        }
        fun signOut(localOnly: Boolean = false) {
            val pending = pendingLogout
            pendingLogout = null
            logout = false
            slot.invalidate()
            writes.launchTask {
                reading = false
                leaving = true
                try {
                    val choice = api.logout(id, pending, localOnly)
                    if (choice != null) {
                        leaving = false
                        pendingLogout = choice
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    leaving = false
                    throw error
                }
            }
        }
        if (logout) ProfileLogoutDialog(site, { logout = false }) { signOut() }
        if (pendingLogout != null) HanimeLogoutChoice(
            dismiss = { pendingLogout = null }, retry = { signOut() }, localOnly = { signOut(localOnly = true) })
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
internal fun HanimeLogoutChoice(dismiss: () -> Unit, retry: () -> Unit, localOnly: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.hanime_logout_unconfirmed)) },
        text = { Text(stringResource(R.string.hanime_logout_explanation)) },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = localOnly) { Text(stringResource(R.string.hanime_logout_device)) }
                Button(onClick = retry) { Text(stringResource(R.string.account_retry)) }
            }
        })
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
    photoVersion: Long = 0L, cacheAvatar: Boolean = true,
    status: @Composable () -> Unit,
) {
    val member = profile?.takeIf { it.id == id }
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Card(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = profileCardShape, colors = profileCardColors()) {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    SiteAvatar(site, member?.avatar, 76, Icons.Default.Person,
                        cacheOnDisk = cacheAvatar, photoVersion = photoVersion, profileOwner = id)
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
                PreferenceAction(stringResource(title), icon, stringResource(hint), enabled = path != null || !busy,
                    trailing = if (path == null) Icons.Default.ChevronRight else Icons.AutoMirrored.Outlined.OpenInNew) {
                    if (path == null) onEdit() else open(path)
                }
            }
            PreferenceGroup {
                if (site == Site.HANIME) {
                    link(R.string.hub_edit_account, R.string.hub_hanime_edit, Icons.Outlined.ManageAccounts, null)
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.hub_avatar_change), Icons.Outlined.Image, enabled = !busy, click = onAvatar)
                    PreferenceDivider()
                    PreferenceAction(stringResource(R.string.hub_password), Icons.Outlined.Password, enabled = !busy, click = onPassword)
                    PreferenceDivider()
                    link(R.string.hub_public_page, R.string.hub_hanime_public, Icons.Outlined.PersonOutline, "/user/$id")
                } else {
                    link(R.string.hub_public_page, R.string.hub_r34_public, Icons.Outlined.PersonOutline, "/members/$id/")
                    PreferenceDivider()
                    link(R.string.hub_edit, R.string.hub_edit_hint, Icons.Outlined.Edit, "/edit-profile/")
                    PreferenceDivider()
                    link(R.string.hub_email, R.string.hub_email_hint, Icons.Outlined.AlternateEmail, "/change-email/")
                    PreferenceDivider()
                    link(R.string.hub_password, R.string.hub_password_hint, Icons.Outlined.Password, "/change-password/")
                    PreferenceDivider()
                    link(R.string.hub_uploads, R.string.hub_uploads_hint, Icons.Outlined.VideoLibrary, "/my/videos/")
                    PreferenceDivider()
                    link(R.string.hub_messages, R.string.hub_messages_hint, Icons.Outlined.MailOutline, "/my/messages/")
                }
            }
            FilledTonalButton(onLogout, Modifier.fillMaxWidth(), enabled = !busy) {
                Icon(Icons.AutoMirrored.Outlined.Logout, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.account_logout))
            }
        }
    }
}
