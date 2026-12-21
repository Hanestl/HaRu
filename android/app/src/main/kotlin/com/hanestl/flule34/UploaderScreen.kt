package com.hanestl.flule34

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hanestl.flule34.account.*
import com.hanestl.flule34.feed.*
import org.json.JSONArray

internal data class Uploader(val id: String, val name: String, val avatar: String, val verified: Boolean) {
    fun encode() = JSONArray(listOf(id, name, avatar, verified)).toString()
    companion object {
        fun decode(value: String) = JSONArray(value).run {
            Uploader(getString(0), getString(1), getString(2), getBoolean(3))
        }
    }
}

@Composable
internal fun UploaderCard(data: Detail, open: (Uploader) -> Unit) {
    if (data.uploader.isBlank()) return
    val enabled = data.video.site == Site.R34 && data.uploaderId.matches(Regex("[0-9]+"))
    val target = Uploader(data.uploaderId, data.uploader, data.uploaderAvatar, data.uploaderVerified)
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().then(if (enabled) Modifier.clickable { open(target) } else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            SiteAvatar(data.video.site, target.avatar, 48, Icons.Outlined.PersonOutline)
            Spacer(Modifier.width(16.dp))
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(target.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
                if (target.verified) VerifiedMark()
            }
            if (enabled) Icon(Icons.Default.ChevronRight, null)
        }
    }
}

@Composable
private fun VerifiedMark() {
    Spacer(Modifier.width(4.dp))
    Icon(Icons.Default.Verified, stringResource(R.string.uploader_verified), Modifier.size(18.dp),
        tint = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UploaderScreen(uploader: Uploader, open: (Video) -> Unit, back: () -> Unit,
    loadProfile: (suspend () -> Profile)? = null, loadVideos: (suspend (Int) -> List<Video>)? = null,
    sessionActive: (() -> Boolean)? = null,
) {
    val app = app()
    val api = accountApi(Site.R34)
    val state: FeedState = viewModel(key = "uploader:${uploader.id}")
    val path = "/members/${uploader.id}/"
    val listing = remember(path) { Listing(Site.R34, null, "", Filters(), path) }
    val timeline = remember(listing) { state.timeline(listing) }
    val tasks = rememberTasks()
    val subscriptions = key(path) { rememberTasks() }
    val lookup = remember(path) { SubscriptionLookup(setOf(path)) }
    var profile by remember(uploader) { mutableStateOf<Profile?>(null) }
    var subscribed by remember(uploader) { mutableStateOf<Boolean?>(null) }
    var login by remember { mutableStateOf(false) }
    var verify by remember { mutableStateOf(false) }
    fun signedIn() = sessionActive?.invoke() ?: !app.prefs.getString("account_R34_id", null).isNullOrBlank()
    fun refresh() = tasks.launchRead { profile = loadProfile?.invoke() ?: app.api.uploaderProfile(uploader.id) }
    val active by rememberUpdatedState(pagingResumed())
    fun subscription() {
        if (!signedIn()) return
        subscriptions.launchRead {
            subscribed = lookup.resolve({ active && signedIn() }) { page -> api.page(Shelf.FOLLOWING, page).items }[path]
        }
    }
    LaunchedEffect(uploader) { refresh() }
    LaunchedEffect(uploader, active) {
        if (active && subscribed == null && subscriptions.error == 0) subscription()
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.haru_go_back)) }
            Text(uploader.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge)
        }
        tasks.Status(Site.R34, ::refresh)
        profile?.let { value ->
            Column(Modifier.fillMaxWidth().padding(16.dp, 14.dp, 16.dp, 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SiteAvatar(Site.R34, value.avatar.ifBlank { uploader.avatar }, 64, Icons.Outlined.PersonOutline)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(value.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (value.verified || uploader.verified) VerifiedMark()
                        }
                        if (value.subscribers.isNotBlank()) Text(value.subscribers)
                    }
                    Spacer(Modifier.width(8.dp))
                    val toggle: () -> Unit = {
                        when {
                            !signedIn() -> login = true
                            subscribed == null -> subscription()
                            else -> subscriptions.launchTask {
                                val next = subscribed != true
                                subscribed = null
                                lookup.restart()
                                api.follow(null, FollowTarget("user", uploader.id, uploader.name, path), next)
                                subscribed = next
                            }
                        }
                    }
                    if (subscriptions.busy) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                    else if (subscribed == true) OutlinedButton(toggle) { Text(stringResource(R.string.uploader_subscribed)) }
                    else if (signedIn() && subscribed == null) {
                        if (subscriptions.error == 0) TextButton(toggle) {
                    Text(stringResource(R.string.account_retry))
                        }
                    } else Button(toggle) { Text(stringResource(R.string.account_follow)) }
                }
                if (subscriptions.error != 0) subscriptions.Status(Site.R34, ::subscription)
                if (value.stats.isNotEmpty()) FlowRow(Modifier.padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    value.stats.take(6).forEach { stat ->
                        Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Text(stat, Modifier.padding(10.dp, 6.dp), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        HorizontalDivider()
        Box(Modifier.weight(1f)) {
            VideoTimeline(app, state, Site.R34, emptyList(), listing, timeline, open,
                columns = LayoutColumns.VIDEO.read(app.prefs),
                hidden = app.prefs.getBoolean("blurThumbnails", false), preview = app.prefs.getBoolean("preview", true),
                prefetch = false, onVerify = { verify = true }, emptyMessage = R.string.uploader_empty,
                fetch = loadVideos ?: { page -> app.api.uploaderVideos(uploader.id, page) })
        }
    }
    if (login) LoginDialog(Site.R34, { login = false }) { login = false; subscription() }
    if (verify) VerificationDialog(Site.R34, { verify = false }) { verify = false; timeline.request(true) }
}
