package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsActive
import com.hanestl.flule34.network.DiscoveryItem
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InteractionPanel(detail: Detail, onVideo: (Video) -> Unit) {
    DetailInteractions(detail, onVideo) { actions, comments, _, _, _ ->
        Column(Modifier.padding(horizontal = 12.dp)) {
            actions()
            comments(rememberLazyListState())
        }
    }
}

internal class CollectionMarks {
    private val known = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    var updating by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set

    fun subscribed(path: String) = known[path] == true

    suspend fun loadMissing(paths: Set<String>, load: suspend (Int) -> List<CollectionItem>) {
        val pending = paths - known.keys
        collectionStatuses(pending) { page ->
            val rows = load(page)
            // Publish each page without overwriting a newer menu or picker result.
            for (row in rows) {
                if (row.path in pending && row.path !in known) known[row.path] = true
            }
            rows
        }
    }

    fun confirm(path: String, value: Boolean) { known[path] = value }

    suspend fun update(path: String, enable: Boolean, write: suspend () -> Unit) {
        if (updating != null) return
        updating = path
        try {
            write()
            confirm(path, enable)
        } finally {
            updating = null
        }
    }
}

internal class ArtistSubscription(val subscribed: Boolean, val busy: Boolean, val toggle: () -> Unit)

internal fun artistMenuAction(
    detail: Detail, signedIn: Boolean, subscription: ArtistSubscription?, requestLogin: () -> Unit,
): ArtistSubscription? {
    if (detail.video.site != Site.HANIME || detail.artists.isEmpty()) return null
    if (!signedIn) return ArtistSubscription(subscribed = false, busy = false, toggle = requestLogin)
    // One video-level target cannot identify which of several artists to change.
    return subscription?.takeIf { detail.artists.size == 1 }
}

@Composable
internal fun CollectionFollowRow(
    target: FollowTarget, signedIn: Boolean, busy: Boolean, load: suspend (Int) -> List<CollectionItem>,
    onResolved: (Boolean) -> Unit = {},
    change: (Boolean) -> Unit,
) {
    val lookup = remember(target, signedIn) { SubscriptionLookup(setOf(target.path)) }
    var retry by remember(target) { mutableIntStateOf(0) }
    var pending by remember(target, signedIn, retry) { mutableStateOf(signedIn) }
    var followed by remember(target, signedIn, retry) { mutableStateOf<Boolean?>(null) }
    val active by rememberUpdatedState(pagingResumed())
    LaunchedEffect(target, signedIn, retry, active) {
        if (active && signedIn && pending) {
            try {
                followed = lookup.resolve({ active }, load)[target.path]
                followed?.let(onResolved)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                followed = null
            } finally {
                pending = false
            }
        }
    }
    val unknown = signedIn && followed == null
    val label = when {
        !signedIn -> R.string.account_login
        unknown -> R.string.account_retry
        followed == true -> R.string.account_unfollow
        else -> R.string.account_follow
    }
    if (pending) LinearProgressIndicator(Modifier.fillMaxWidth())
    else ListItem(headlineContent = { Text(stringResource(label)) },
        leadingContent = {
            Icon(when {
                unknown -> Icons.Default.Refresh
                followed == true -> Icons.Outlined.NotificationsOff
                else -> Icons.Outlined.NotificationsActive
            }, null)
        },
        modifier = Modifier.clickable(enabled = !busy) {
            if (unknown) retry++ else change(followed != true)
        })
}

@Composable
internal fun DetailInteractions(
    detail: Detail, onVideo: (Video) -> Unit,
    cached: AccountApi.(Video, String?) -> R34Buttons = AccountApi::cachedButtons,
    fetch: suspend AccountApi.(Video) -> Actions = AccountApi::actions,
    accountPrefs: android.content.SharedPreferences = app().prefs,
    content: @Composable (actions: @Composable () -> Unit, comments: @Composable (LazyListState) -> Unit,
                          subscription: ArtistSubscription?, marks: CollectionMarks,
                          collectionAction: @Composable (DiscoveryItem, () -> Unit) -> Unit) -> Unit,
) = key(detail.video.site, detail.video.id) {
    val video = detail.video
    val api = accountApi(video.site)
    val hanime = video.site == Site.HANIME
    var login by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val accountKey = "account_${video.site.name}_id"
    val slice = remember(accountKey) { SettingsSlice(text = setOf(accountKey)) }
    val owner = rememberPreferenceValues(accountPrefs, slice)[accountKey] as? String
    val tasks = key(owner) { rememberTasks() }
    // A warm read must not disable buttons or interfere with a pending write.
    val reads = key(owner) { rememberTasks() }
    var buttons by remember(owner) { mutableStateOf(api.cached(video, owner)) }
    val actions = buttons.actions
    var initialRows by remember(owner) { mutableStateOf<List<Comment>?>(null) }
    var picker by remember(owner) { mutableStateOf<Shelf?>(null) }
    val marks = remember(owner) { CollectionMarks() }
    val paths = remember(detail.collections, actions?.targets) {
        detail.collections.mapNotNull { actions?.collectionTarget(it)?.path }.toSet()
    }
    LaunchedEffect(marks, paths) {
        val account = owner ?: return@LaunchedEffect
        if (hanime || paths.isEmpty()) return@LaunchedEffect
        try {
            marks.loadMissing(paths) { page ->
                if (accountPrefs.getString(accountKey, null) != account) throw CancellationException("Account changed")
                api.page(Shelf.FOLLOWING, page).items
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Opening a collection still performs a retryable, paginated lookup.
        }
    }
    fun current() = accountPrefs.getString(accountKey, null) == owner
    fun authenticated() = !owner.isNullOrBlank() && current()
    suspend fun loadActions() {
        if (!current()) return
        val loaded = api.fetch(video)
        if (!current()) return
        buttons = R34Buttons(loaded)
        // Only seed the discussion once. A later button read must not roll back a manual refresh.
        if (!hanime && initialRows == null) initialRows = loaded.comments
    }
    val refresh = {
        tasks.error = 0
        reads.launchRead { loadActions() }
    }
    var pending by remember(owner) { mutableStateOf<DetailMutation?>(null) }
    val busy = tasks.busy
    fun change(action: DetailMutation? = null, membership: Boolean? = null, block: suspend () -> Unit) {
        if (busy) return
        if (!authenticated()) login = true
        else tasks.launchTask {
            if (!current()) return@launchTask
            pending = action
            try {
                block()
                if (!current()) return@launchTask
                // Keep confirmed membership changes; an immediate website read can still be stale.
                if (membership != null) {
                    val updated = api.cachedButtons(video, owner)
                    buttons = R34Buttons((updated.actions ?: actions)?.copy(favorite = membership), membership)
                } else if (hanime) {
                    val updated = api.cachedButtons(video, owner)
                    if (updated.actions != null) buttons = updated else loadActions()
                } else loadActions()
            } finally { pending = null }
        }
    }
    LaunchedEffect(owner) { refresh() }
    // Hanime exposes one subscription ID per video, not one per metadata chip.
    val subscription = actions?.let { state ->
        val target = state.targets.singleOrNull()
        if (!hanime || target == null || target.type != "artist" || target.id.isBlank()) null
        else ArtistSubscription(state.subscribed, busy) {
            change { api.follow(video, target, !state.subscribed) }
        }
    }
    content({
        Column(Modifier.fillMaxWidth().testTag("detail-site")) {
            Box(Modifier.padding(horizontal = 16.dp)) { ActionGroupTitle(video.site) }
            when {
                !authenticated() -> SiteLoginRow { login = true }
                actions == null -> Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center) {
                    // A cached shelf hit alone must not shift the other controls during loading.
                    if (reads.error != 0) reads.Status(video.site, refresh)
                    else LinearProgressIndicator(Modifier.fillMaxWidth().testTag("site-loading"))
                }
                else -> {
                    DetailActionRow {
                        if (hanime) HanimeRatingButtons(actions, pending, busy) { positive, enable ->
                            change(if (positive) DetailMutation.Like else DetailMutation.Dislike) {
                                api.rate(video, positive, enable)
                            }
                        }
                        DetailMembershipButtons(video.site, actions, pending, busy,
                            favorite = buttons.favorite ?: actions.favorite, toggle = { selected ->
                                change(DetailMutation.Membership, membership = !selected) { api.membership(video, !selected) }
                            }, playlist = { if (authenticated()) picker = Shelf.PLAYLISTS else login = true })
                        if (actions.targets.isNotEmpty() && (!hanime || subscription != null)) {
                            ActionChip(Icons.Default.PersonAdd, if (actions.subscribed) R.string.account_unfollow else R.string.account_follow,
                                actions.subscribed, enabled = !busy) {
                                if (hanime) subscription?.toggle?.invoke()
                                else if (authenticated()) picker = Shelf.FOLLOWING else login = true
                            }
                        }
                    }
                    if (pending == null) tasks.Status(video.site, refresh)
                    if (reads.error != 0 && tasks.error == 0 && !tasks.busy) reads.Status(video.site, refresh)
                }
            }
        }
    }, { list ->
        // A malformed embedded discussion still leaves the buttons usable. Fetch it independently on visit.
        Comments(api, video, initialRows, list, pendingActions = reads.takeIf {
            !hanime && initialRows == null && (actions == null || it.busy || it.error != 0)
        },
            retryActions = refresh, owner = owner, revision = revision)
    }, artistMenuAction(detail, owner != null, subscription) { login = true }, marks, { item, dismiss ->
        val target = actions?.collectionTarget(item)
        if (!hanime && target != null) {
            val currentOwner = owner
            key(currentOwner, marks) {
                CollectionFollowRow(target, currentOwner != null, busy, load = { page ->
                    api.page(Shelf.FOLLOWING, page).items
                }, onResolved = { marks.confirm(target.path, it) }) { enable ->
                    dismiss()
                    if (currentOwner == null) login = true
                    else if (currentOwner == accountPrefs.getString(accountKey, null)) {
                        change { marks.update(target.path, enable) { api.follow(video, target, enable) } }
                    }
                }
            }
        }
    })
    if (login) LoginDialog(video.site, { login = false }) { login = false; revision++; if (current()) refresh() }
    picker?.let { shelf ->
        CollectionPicker(api, video, shelf, actions ?: Actions(), onVideo, onFollowChanged = marks::confirm,
            detailLoading = reads.busy) {
            picker = null
            val updated = api.cachedButtons(video, owner)
            buttons = updated
            if (!hanime) refresh()
            else if (updated.actions == null) reads.launchRefresh { loadActions() }
        }
    }
}

internal enum class DetailMutation { Like, Dislike, Membership }

@Composable
internal fun HanimeRatingButtons(
    state: Actions, pending: DetailMutation? = null, busy: Boolean = pending != null,
    rate: (Boolean, Boolean) -> Unit,
) {
    ActionChip(if (state.liked) Icons.Default.ThumbUp else Icons.Outlined.ThumbUp,
        if (state.liked) R.string.detail_action_liked else R.string.detail_action_like, state.liked, state.likes,
        enabled = !busy, loading = pending == DetailMutation.Like) {
        rate(true, !state.liked)
    }
    ActionChip(if (state.disliked) Icons.Default.ThumbDown else Icons.Outlined.ThumbDown,
        R.string.account_dislike, state.disliked, state.dislikes, countOnly = true,
        enabled = !busy, loading = pending == DetailMutation.Dislike) {
        rate(false, !state.disliked)
    }
}

@Composable
internal fun SiteLoginRow(login: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.device_site_login), Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FilledTonalButton(login) { Text(stringResource(R.string.account_login)) }
    }
}

@Composable
internal fun DetailMembershipButtons(
    site: Site, state: Actions, pending: DetailMutation? = null, busy: Boolean = pending != null,
    favorite: Boolean = state.favorite, toggle: (Boolean) -> Unit, playlist: () -> Unit,
) {
    val hanime = site == Site.HANIME
    @Composable fun playlistButton() {
        ActionChip(Icons.AutoMirrored.Filled.PlaylistAdd, R.string.account_lists,
            state.playlists.isNotEmpty(), enabled = !busy, click = playlist)
    }
    if (hanime) playlistButton()
    val icon = when {
        hanime -> if (favorite) Icons.Default.Bookmark else Icons.Default.BookmarkBorder
        else -> if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder
    }
    val label = when {
        hanime -> if (favorite) R.string.detail_action_saved else R.string.account_saved
        else -> if (favorite) R.string.detail_action_favorited else R.string.account_favorites
    }
    ActionChip(icon, label, favorite, enabled = !busy, loading = pending == DetailMutation.Membership) {
        toggle(favorite)
    }
    if (!hanime) playlistButton()
}

@Composable
private fun ActionChip(
    icon: ImageVector, label: Int, selected: Boolean, number: Int? = null,
    countOnly: Boolean = false, enabled: Boolean = true, loading: Boolean = false, click: () -> Unit,
) {
    OutlinedButton(onClick = click, enabled = enabled, modifier = Modifier.semantics { this.selected = selected },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = if (selected) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.outlinedButtonColors()) {
        val title = stringResource(label)
        Icon(icon, if (countOnly) title else null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(when {
            number == null -> title
            countOnly -> number.toString()
            else -> "$title · $number"
        }, modifier = Modifier.weight(1f, fill = false))
        if (loading) {
            Spacer(Modifier.width(8.dp))
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
internal fun FollowPicker(
    targets: List<FollowTarget>, load: suspend (Int) -> List<CollectionItem>,
    write: suspend (FollowTarget, Boolean) -> Unit, close: () -> Unit,
) {
    val paths = remember(targets) { targets.map { it.path }.toSet() }
    val tasks = key(paths) { rememberTasks() }
    val lookup = remember(paths) { SubscriptionLookup(paths) }
    val confirmed = remember(paths) { mutableMapOf<String, Boolean>() }
    var statuses by remember(paths) { mutableStateOf(emptyMap<String, Boolean>()) }
    val active by rememberUpdatedState(pagingResumed())
    fun refresh() {
        tasks.launchRead { statuses = lookup.resolve({ active }, load) + confirmed }
    }
    LaunchedEffect(paths) { refresh() }
    fun dismiss() { if (!tasks.writing) close() }
    AlertDialog(onDismissRequest = ::dismiss, title = { Text(stringResource(Shelf.FOLLOWING.label)) },
        text = {
            Column {
                tasks.Status(Site.R34, ::refresh)
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(targets, key = { it.path }) { target ->
                        val followed = statuses[target.path]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(target.name, Modifier.weight(1f).padding(vertical = 12.dp))
                            if (followed != null) TextButton(enabled = !tasks.busy && tasks.error == 0, onClick = {
                                tasks.launchTask {
                                    lookup.restart()
                                    confirmed.remove(target.path)
                                    write(target, !followed)
                                    confirmed[target.path] = !followed
                                    statuses = statuses + (target.path to !followed)
                                }
                            }) { Text(stringResource(if (followed) R.string.account_unfollow else R.string.account_follow)) }
                        }
                    }
                }
                if (!tasks.busy && tasks.error == 0 && statuses.size < paths.size) {
                    TextButton(onClick = ::refresh) {
                        Text(stringResource(R.string.account_retry))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(::dismiss, enabled = !tasks.writing) { Text(stringResource(R.string.account_done)) }
        })
}

// Only confirmed writes count. The initial selection may be incomplete, and the user
// can undo a removal before closing the picker.
internal class PlaylistMembershipEdits(initial: Set<String>) {
    private val confirmed = mutableStateMapOf<String, Boolean>()
    private var refreshed by mutableStateOf<Set<String>?>(initial)
    private var followDetail = true

    val selected: Set<String>? get() = refreshed?.let { base ->
        if (confirmed.isEmpty()) base else base.toMutableSet().apply {
            for ((id, include) in confirmed) if (include) add(id) else remove(id)
        }
    }

    fun detailUpdated(playlists: Set<String>) {
        if (followDetail) refreshed = playlists
    }

    fun playlistCreated(hanime: Boolean) {
        followDetail = false
        if (hanime) refreshed = null
    }

    fun needsRecheck(pages: ShelfPages): Boolean {
        // Missing IDs may simply be on the next page. A confirmed write outranks a stale count.
        if (!followDetail || pages.number == 0) return false
        val pending = refreshed.orEmpty() - confirmed.keys
        if (pending.isEmpty()) return false
        val items = pages.content.items
        return items.any { it.videoCount == 0 && it.id in pending } ||
            (pages.end && !items.mapTo(mutableSetOf()) { it.id }.containsAll(pending))
    }

    suspend fun refresh(loadSelection: suspend () -> Set<String>, reloadDirectory: suspend () -> Unit = {}) {
        val selection = loadSelection()
        // ShelfPages publishes only on success. Keep the old pair visible if either read fails.
        reloadDirectory()
        followDetail = false
        refreshed = selection
    }

    suspend fun change(id: String, include: Boolean, write: suspend () -> Unit) {
        if (refreshed == null) rejected()
        write()
        confirmed[id] = include
    }

    fun finish(onRemoved: (String) -> Unit) {
        confirmed.filterValues { !it }.keys.forEach(onRemoved)
        confirmed.clear()
    }
}

@Composable
internal fun rememberPlaylistEdits(video: Video, initial: Set<String>): PlaylistMembershipEdits {
    val edits = remember(video.site, video.id) { PlaylistMembershipEdits(initial) }
    SideEffect { edits.detailUpdated(initial) }
    return edits
}

@Composable
internal fun CollectionPicker(api: AccountApi, video: Video, shelf: Shelf, state: Actions,
                             onVideo: (Video) -> Unit, onFollowChanged: (String, Boolean) -> Unit = { _, _ -> },
                             onPlaylistRemoved: (String) -> Unit = {}, detailLoading: Boolean = false, close: () -> Unit) {
    if (shelf == Shelf.FOLLOWING) {
        FollowPicker(state.targets, load = { api.page(shelf, it).items }, write = { target, enable ->
            api.follow(video, target, enable)
            onFollowChanged(target.path, enable)
        }, close = close)
        return
    }
    val tasks = rememberTasks()
    val pages = rememberShelfPages(tasks) { api.page(shelf, it) }
    val edits = rememberPlaylistEdits(video, state.playlists)
    var create by remember { mutableStateOf(false) }
    val selection = edits.selected
    val loadSelection: suspend () -> Set<String> = { api.actions(video).playlists }
    fun refresh() {
        tasks.launchRead { edits.refresh(loadSelection) { pages.load(1) } }
    }
    val canRecheck = !detailLoading && !create && !tasks.busy && tasks.error == 0
    LaunchedEffect(pages.content, pages.end, selection, canRecheck) {
        if (canRecheck && edits.needsRecheck(pages)) {
            tasks.launchRead { edits.refresh(loadSelection) }
        }
    }
    fun finish() {
        edits.finish(onPlaylistRemoved)
        close()
    }
    var browse by remember { mutableStateOf<CollectionItem?>(null) }
    PlaylistMembershipDialog(api.site, tasks, pages, selection, refresh = ::refresh, write = { id, include ->
        edits.change(id, include) { api.membership(video, include, id) }
    }, browse = { browse = it }, create = { create = true }, close = ::finish)
    if (create) PlaylistEditor(api, null, PlaylistForm(), video, { create = false }) {
        create = false
        edits.playlistCreated(api.site == Site.HANIME)
        refresh()
    }
    browse?.let { list -> key(list.id) {
        val preview = rememberTasks()
        val previewPages = rememberShelfPages(preview) { api.page(shelf, it, list) }
        val videos = previewPages.content.videos
        AlertDialog(onDismissRequest = { browse = null }, title = { Text(list.name) }, text = {
            Column {
                preview.Status(api.site) { preview.launchRead { previewPages.load(1) } }
                if (previewPages.end && videos.isEmpty()) Text(stringResource(R.string.account_empty))
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(videos, key = { it.id }) { entry ->
                        VideoRow(entry, { if (!tasks.writing) { finish(); onVideo(it) } })
                    }
                        if (!previewPages.end && previewPages.number > 0 && preview.error == 0) item {
                            PageBoundary(previewPages.number, !preview.busy) { previewPages.requestNext(preview) }
                        }
                }
            }
        }, confirmButton = { TextButton({ browse = null }) { Text(stringResource(R.string.account_close)) } })
    } }
}

@Composable
internal fun PlaylistMembershipDialog(
    site: Site, tasks: Tasks, pages: ShelfPages, selected: Set<String>?,
    write: suspend (String, Boolean) -> Unit, browse: (CollectionItem) -> Unit, create: () -> Unit, close: () -> Unit,
    refresh: () -> Unit = { tasks.launchRead { pages.load(1) } },
) {
    fun dismiss() { if (!tasks.writing) close() }
    AlertDialog(onDismissRequest = ::dismiss, title = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(Shelf.PLAYLISTS.label), Modifier.weight(1f))
            Tool(Icons.Default.Refresh, R.string.account_refresh, !tasks.busy, refresh)
        }
    },
        text = {
            Column {
                tasks.Status(site, refresh)
                if (pages.end && pages.content.items.isEmpty() && !tasks.busy && tasks.error == 0) {
                    Text(stringResource(if (site == Site.HANIME) R.string.libscope_han_directory_empty else R.string.account_empty))
                }
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(pages.content.items, key = { it.id }) { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (selected != null) Checkbox(item.id in selected, enabled = !tasks.busy, onCheckedChange = { include ->
                                tasks.launchTask { write(item.id, include) }
                            })
                            Text(item.name, Modifier.weight(1f).clickable(enabled = !tasks.writing) {
                                if (!tasks.writing) browse(item)
                            }.padding(8.dp))
                        }
                    }
                    if (!pages.end && pages.number > 0 && tasks.error == 0) item {
                        PageBoundary(pages.number, !tasks.busy) { pages.requestNext(tasks) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(::dismiss, enabled = !tasks.writing) { Text(stringResource(R.string.account_done)) }
        },
        dismissButton = {
            TextButton({ if (!tasks.busy && selected != null) create() }, enabled = !tasks.busy && selected != null) {
                Text(stringResource(R.string.account_new))
            }
        })
}
