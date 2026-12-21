package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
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
import androidx.compose.ui.semantics.stateDescription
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

    fun status(path: String): Boolean? = known[path]
    fun subscribed(path: String) = status(path) == true

    suspend fun loadMissing(
        paths: Set<String>, lookup: SubscriptionLookup = SubscriptionLookup(paths),
        continueWhile: (() -> Boolean)? = null, load: suspend (Int) -> List<CollectionItem>,
    ) {
        val pending = paths - known.keys
        if (pending.isEmpty()) return
        val read: suspend (Int) -> List<CollectionItem> = { page ->
            val rows = load(page)
            // Publish each positive match immediately without overwriting a newer decision.
            for (row in rows) {
                if (row.path in pending && row.path !in known) known[row.path] = true
            }
            rows
        }
        val result = if (continueWhile == null) lookup.next(read) else lookup.resolve(continueWhile, read)
        // Only a verified end of the list establishes a negative result.
        for ((path, value) in result) if (path in pending && path !in known) known[path] = value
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

internal class ArtistSubscription(
    val subscribed: Boolean, val busy: Boolean, val identity: Any? = null,
    val unresolved: Boolean = false, val toggle: () -> Unit,
)

internal class DetailSubscriptions(
    val hanime: ArtistSubscription?, val collection: (DiscoveryItem) -> ArtistSubscription?,
)

@Composable
internal fun DetailSubscriptionButton(name: String, action: ArtistSubscription) {
    when {
        action.unresolved && action.busy -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        action.subscribed -> {
            var confirm by remember(name, action.identity) { mutableStateOf(false) }
            UnsubscribeIcon(name, enabled = !action.busy) { confirm = true }
            if (confirm) ConfirmRuleUnsubscribe(name, { confirm = false }) {
                confirm = false
                if (!action.busy) action.toggle()
            }
        }
        else -> TextButton(onClick = action.toggle, enabled = !action.busy,
            modifier = Modifier.widthIn(max = 144.dp)) {
            Text(stringResource(if (action.unresolved) R.string.account_retry else R.string.account_follow))
        }
    }
}

internal fun artistMenuAction(
    detail: Detail, signedIn: Boolean, subscription: ArtistSubscription?, requestLogin: () -> Unit,
): ArtistSubscription? {
    if (detail.video.site != Site.HANIME || detail.artists.isEmpty()) return null
    if (!signedIn) return ArtistSubscription(subscribed = false, busy = false, toggle = requestLogin)
    // One video-level target cannot identify which of several artists to change.
    return subscription?.takeIf { detail.artists.size == 1 }
}

// Detach completed errors and in-flight warm reads together. A late response has
// neither the right to update buttons nor an error surface in the new generation.
internal class DetailReads(private val scope: kotlinx.coroutines.CoroutineScope) {
    var active by mutableStateOf(Tasks(scope))
        private set

    fun retire() { active = Tasks(scope) }

    fun launch(load: suspend () -> Actions, publish: (Actions) -> Unit) {
        val read = active
        read.launchRead {
            if (read !== active) return@launchRead
            val state = load()
            if (read === active) publish(state)
        }
    }
}

private class DetailLookup(val marks: CollectionMarks, paths: Set<String>) {
    val cursor = SubscriptionLookup(paths)
    var retry by mutableIntStateOf(0)
    var resolving by mutableStateOf(paths.isNotEmpty())

    fun action(target: FollowTarget, busy: Boolean, change: (Boolean) -> Unit): ArtistSubscription {
        val followed = marks.status(target.path)
        if (followed == null) return ArtistSubscription(false, resolving || busy, unresolved = true) {
            if (!resolving) retry++
        }
        return ArtistSubscription(followed, busy, marks to target) {
            if (marks.status(target.path) == followed) change(!followed)
        }
    }
}

@Composable
private fun rememberDetailLookup(
    marks: CollectionMarks, paths: Set<String>, load: suspend (Int) -> List<CollectionItem>,
): DetailLookup {
    val state = remember(marks, paths) { DetailLookup(marks, paths) }
    val active by rememberUpdatedState(pagingResumed())
    LaunchedEffect(state, state.retry, active, marks.updating) {
        if (paths.isEmpty() || !active || marks.updating != null) return@LaunchedEffect
        state.resolving = true
        try {
            // Passive reads remain capped at one batch. A retry resumes the shared cursor.
            val resume: (() -> Boolean)? = if (state.retry == 0) null else ({ active })
            marks.loadMissing(paths, state.cursor, resume, load)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Keep resolved rows and allow any unresolved row to retry the shared lookup.
        } finally { state.resolving = false }
    }
    return state
}

@Composable
internal fun CollectionFollowRow(
    target: FollowTarget, signedIn: Boolean, busy: Boolean, load: suspend (Int) -> List<CollectionItem>,
    change: (Boolean) -> Unit,
) {
    val marks = remember(target, signedIn) { CollectionMarks() }
    val lookup = rememberDetailLookup(marks, if (signedIn) setOf(target.path) else emptySet(), load)
    val action = if (signedIn) lookup.action(target, busy, change) else ArtistSubscription(false, busy) { change(true) }
    CollectionFollowRow(target.name, action)
}

@Composable
private fun CollectionFollowRow(name: String, action: ArtistSubscription) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f))
        DetailSubscriptionButton(name, action)
    }
}

@Composable
internal fun DetailInteractions(
    detail: Detail, onVideo: (Video) -> Unit,
    cached: AccountApi.(Video, String?) -> R34Buttons = AccountApi::cachedButtons,
    fetch: suspend AccountApi.(Video) -> Actions = AccountApi::actions,
    accountPrefs: android.content.SharedPreferences = app().prefs,
    content: @Composable (actions: @Composable () -> Unit, comments: @Composable (LazyListState) -> Unit,
                          subscriptions: DetailSubscriptions, marks: CollectionMarks,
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
    val readScope = key(owner) { rememberCoroutineScope() }
    val channel = remember(readScope) { DetailReads(readScope) }
    val reads = channel.active
    var buttons by remember(owner) { mutableStateOf(api.cached(video, owner)) }
    val actions = buttons.actions
    var initialRows by remember(owner) { mutableStateOf<List<Comment>?>(null) }
    var picker by remember(owner) { mutableStateOf<Shelf?>(null) }
    val marks = remember(owner) { CollectionMarks() }
    val paths = remember(owner, detail.collections, actions?.targets) {
        if (hanime || owner.isNullOrBlank()) emptySet()
        else detail.collections.mapNotNull { actions?.collectionTarget(it)?.path }.toSet()
    }
    val lookup = rememberDetailLookup(marks, paths) { page ->
        if (accountPrefs.getString(accountKey, null) != owner) throw CancellationException("Account changed")
        api.page(Shelf.FOLLOWING, page).items
    }
    fun current() = accountPrefs.getString(accountKey, null) == owner
    fun authenticated() = !owner.isNullOrBlank() && current()
    suspend fun fetchActions(): Actions {
        if (!current()) throw CancellationException("Account changed")
        return api.fetch(video)
    }
    fun publish(loaded: Actions) {
        if (!current()) return
        buttons = R34Buttons(loaded)
        // Only seed the discussion once. A later button read must not roll back a manual refresh.
        if (!hanime && initialRows == null) initialRows = loaded.comments
    }
    val refresh = {
        tasks.error = 0
        channel.launch(::fetchActions, ::publish)
    }
    var pending by remember(owner) { mutableStateOf<DetailMutation?>(null) }
    val busy = tasks.busy
    fun change(action: DetailMutation? = null, membership: Boolean? = null, block: suspend () -> Unit) {
        if (busy) return
        if (!authenticated()) login = true
        else tasks.launchTask {
            if (!current()) return@launchTask
            channel.retire()
            pending = action
            try {
                block()
                if (!current()) return@launchTask
                val updated = api.cached(video, owner)
                when {
                    // An immediate website read can still be stale.
                    membership != null -> buttons = R34Buttons((updated.actions ?: actions)?.copy(favorite = membership), membership)
                    hanime && updated.actions != null -> buttons = updated
                    else -> {
                        // A cold cache can require a read even though the POST is final.
                        if (action != null && actions != null) buttons = R34Buttons(actions.previewChange(action))
                        tasks.readAfterWrite(R.string.detail_change_refresh_failed) { publish(fetchActions()) }
                    }
                }
            } finally { pending = null }
        }
    }
    LaunchedEffect(owner) { refresh() }
    // Hanime exposes one subscription ID per video, not one per metadata chip.
    val subscription = actions?.let { state ->
        val target = state.targets.singleOrNull()
        if (!hanime || target == null || target.type != "artist" || target.id.isBlank()) null
        else ArtistSubscription(state.subscribed, busy, marks to target) {
            change { api.follow(video, target, !state.subscribed) }
        }
    }
    fun collectionSubscription(item: DiscoveryItem): ArtistSubscription? {
        if (hanime || item.kind !in setOf("model", "category")) return null
        if (owner.isNullOrBlank()) return ArtistSubscription(false, false) { login = true }
        val target = actions?.collectionTarget(item) ?: return null
        return lookup.action(target, busy) { enable ->
            if (authenticated()) change {
                marks.update(target.path, enable) {
                    api.follow(video, target, enable)
                    lookup.cursor.restart()
                }
            }
        }
    }
    val subscriptions = DetailSubscriptions(
        artistMenuAction(detail, !owner.isNullOrBlank(), subscription) { login = true }, ::collectionSubscription,
    )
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
    }, subscriptions, marks, { item, dismiss ->
        collectionSubscription(item)?.let { action ->
            CollectionFollowRow(item.title, ArtistSubscription(action.subscribed, action.busy,
                action.identity, action.unresolved) {
                if (!action.unresolved) dismiss()
                action.toggle()
            })
        }
    })
    if (login) LoginDialog(video.site, { login = false }) { login = false; revision++; if (current()) refresh() }
    picker?.let { shelf ->
        CollectionPicker(api, video, shelf, actions ?: Actions(), onVideo, onFollowChanged = marks::confirm,
            detailLoading = reads.busy, owner = owner, accountPrefs = accountPrefs) {
            picker = null
            if (authenticated()) {
                channel.retire()
                val updated = api.cached(video, owner)
                buttons = updated
                if (!hanime || updated.actions == null) refresh()
            }
        }
    }
}

internal enum class DetailMutation { Like, Dislike, Membership }

// Derive a transient visual only. The original snapshot remains the rollback state.
internal fun Actions.previewChange(pending: DetailMutation?): Actions = when (pending) {
    DetailMutation.Like -> withRating(positive = true, enable = !liked)
    DetailMutation.Dislike -> withRating(positive = false, enable = !disliked)
    DetailMutation.Membership -> copy(favorite = !favorite)
    null -> this
}

@Composable
internal fun HanimeRatingButtons(
    state: Actions, pending: DetailMutation? = null, busy: Boolean = pending != null,
    rate: (Boolean, Boolean) -> Unit,
) {
    val preview = state.previewChange(pending)
    ActionChip(if (preview.liked) Icons.Default.ThumbUp else Icons.Outlined.ThumbUp,
        if (state.liked) R.string.detail_action_liked else R.string.detail_action_like, preview.liked, state.likes,
        enabled = !busy, loading = pending == DetailMutation.Like) {
        rate(true, !state.liked)
    }
    ActionChip(if (preview.disliked) Icons.Default.ThumbDown else Icons.Outlined.ThumbDown,
        R.string.account_dislike, preview.disliked, state.dislikes, countOnly = true,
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
    val saving = pending == DetailMutation.Membership
    val preview = if (saving) !favorite else favorite
    val icon = when {
        hanime -> if (preview) Icons.Default.Bookmark else Icons.Default.BookmarkBorder
        else -> if (preview) Icons.Default.Favorite else Icons.Default.FavoriteBorder
    }
    val label = when {
        hanime -> if (favorite) R.string.detail_action_saved else R.string.account_saved
        else -> if (favorite) R.string.detail_action_favorited else R.string.account_favorites
    }
    ActionChip(icon, label, preview, enabled = !busy, loading = saving) {
        toggle(favorite)
    }
    if (!hanime) playlistButton()
}

@Composable
private fun ActionChip(
    icon: ImageVector, label: Int, selected: Boolean, number: Int? = null,
    countOnly: Boolean = false, enabled: Boolean = true, loading: Boolean = false, click: () -> Unit,
) {
    val waiting = if (loading) stringResource(R.string.detail_change_pending) else null
    val palette = MaterialTheme.colorScheme
    OutlinedButton(onClick = click, enabled = enabled, modifier = Modifier.semantics {
        this.selected = selected
        if (waiting != null) stateDescription = waiting
    }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = when {
            loading -> ButtonDefaults.outlinedButtonColors(
                disabledContainerColor = if (selected) palette.secondaryContainer else palette.surface,
                disabledContentColor = if (selected) palette.onSecondaryContainer else palette.onSurfaceVariant)
            selected -> ButtonDefaults.filledTonalButtonColors()
            else -> ButtonDefaults.outlinedButtonColors()
        }) {
        val title = stringResource(label)
        val pulse = animateFloatAsState(if (loading) 1.14f else 1f, tween(125), label = "PendingAction")
        Icon(icon, if (countOnly) title else null, Modifier.size(18.dp).graphicsLayer {
            scaleX = pulse.value
            scaleY = pulse.value
        })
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
                            if (followed != null) DetailSubscriptionButton(target.name,
                                ArtistSubscription(followed, tasks.busy || tasks.error != 0, target) {
                                    tasks.launchTask {
                                        lookup.restart()
                                        confirmed.remove(target.path)
                                        write(target, !followed)
                                        confirmed[target.path] = !followed
                                        statuses = statuses + (target.path to !followed)
                                    }
                                })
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
                             onPlaylistRemoved: (String) -> Unit = {}, detailLoading: Boolean = false,
                             accountPrefs: android.content.SharedPreferences = app().prefs,
                             owner: String? = accountPrefs.getString("account_${video.site.name}_id", null), close: () -> Unit) {
    val accountKey = "account_${video.site.name}_id"
    val openedBy = remember(accountPrefs, video.site, video.id, shelf) { owner }
    fun current() = !openedBy.isNullOrBlank() && openedBy == owner &&
        accountPrefs.getString(accountKey, null) == openedBy
    if (!current()) {
        LaunchedEffect(Unit) { close() }
        return
    }
    key(accountPrefs, openedBy, video.site, video.id, shelf) {
        OwnerCollectionPicker(api, video, shelf, state, onVideo, onFollowChanged, onPlaylistRemoved,
            detailLoading, ::current, close)
    }
}

@Composable
private fun OwnerCollectionPicker(api: AccountApi, video: Video, shelf: Shelf, state: Actions,
                                  onVideo: (Video) -> Unit, onFollowChanged: (String, Boolean) -> Unit,
                                  onPlaylistRemoved: (String) -> Unit, detailLoading: Boolean,
                                  current: () -> Boolean, close: () -> Unit) {
    fun checkOwner() { if (!current()) throw CancellationException("Account changed") }
    suspend fun page(number: Int, list: CollectionItem? = null): Page {
        checkOwner()
        return api.page(shelf, number, list).also { checkOwner() }
    }
    if (shelf == Shelf.FOLLOWING) {
        FollowPicker(state.targets, load = { page(it).items }, write = { target, enable ->
            checkOwner()
            api.follow(video, target, enable)
            checkOwner()
            onFollowChanged(target.path, enable)
        }, close = close)
        return
    }
    val tasks = rememberTasks()
    val pages = rememberShelfPages(tasks) { page(it) }
    val edits = rememberPlaylistEdits(video, state.playlists)
    var create by remember { mutableStateOf(false) }
    val selection = edits.selected
    val loadSelection: suspend () -> Set<String> = {
        checkOwner()
        api.actions(video).playlists.also { checkOwner() }
    }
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
        if (current()) edits.finish(onPlaylistRemoved)
        close()
    }
    var browse by remember { mutableStateOf<CollectionItem?>(null) }
    PlaylistMembershipDialog(api.site, tasks, pages, selection, refresh = ::refresh, write = { id, include ->
        edits.change(id, include) {
            checkOwner()
            api.membership(video, include, id)
            checkOwner()
        }
    }, browse = { if (current()) browse = it }, create = { if (current()) create = true }, close = ::finish)
    if (create) PlaylistEditor(api, null, PlaylistForm(), video, { create = false }) {
        create = false
        if (current()) {
            edits.playlistCreated(api.site == Site.HANIME)
            refresh()
        }
    }
    browse?.let { list -> key(list.id) {
        val preview = rememberTasks()
        val previewPages = rememberShelfPages(preview) { page(it, list) }
        val videos = previewPages.content.videos
        AlertDialog(onDismissRequest = { browse = null }, title = { Text(list.name) }, text = {
            Column {
                preview.Status(api.site) { preview.launchRead { previewPages.load(1) } }
                if (previewPages.end && videos.isEmpty()) Text(stringResource(R.string.account_empty))
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(videos, key = { it.id }) { entry ->
                        VideoRow(entry, { if (!tasks.writing && current()) { finish(); onVideo(it) } })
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
