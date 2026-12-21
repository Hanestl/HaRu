package com.hanestl.flule34.account

import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.feed.PreviewDialog
import com.hanestl.flule34.translate.TranslationQuery
import com.hanestl.flule34.translate.rememberTranslationQuery
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import com.hanestl.flule34.storage.libraryFilterSaver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.compose.BackHandler
import android.content.SharedPreferences

@Composable
fun AccountScreen(site: Site, onVideo: (Video) -> Unit, session: String = "") = key(site) {
    val prefs = app().prefs
    val accountKey = "account_${site.name}_id"
    var user by remember { mutableStateOf(prefs.getString(accountKey, null)) }
    DisposableEffect(prefs, accountKey) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
            if (changed == accountKey || changed == null) user = store.getString(accountKey, null)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        user = prefs.getString(accountKey, null)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    AccountLibraryContent(site, user, session) { shelf, active ->
        val owner = user?.takeIf { it.isNotBlank() } ?: return@AccountLibraryContent
        AccountShelf(accountApi(site), shelf, onVideo, active, ShelfKey(site, "$session:$owner", shelf))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountLibraryContent(
    site: Site, user: String?, session: String = "", content: @Composable (Shelf, Boolean) -> Unit,
) {
    val tabs = libraryShelves(site)
    var selected by rememberSaveable { mutableIntStateOf(0) }
    // Keep the selected tab across sign-in, but never reuse another account’s shelf state.
    val owner = user?.takeIf { it.isNotBlank() }?.let { "${site.name}:$session:$it" }
    val shelves = rememberSaveableStateHolder()
    var previousOwner by rememberSaveable { mutableStateOf<String?>(null) }
    if (owner != previousOwner) SideEffect {
        previousOwner?.let { shelves.removeState(it) }
        previousOwner = owner
    }
    val pager = if (owner != null) rememberPagerState(initialPage = selected) { tabs.size } else null
    if (pager != null) {
        LaunchedEffect(pager.settledPage) { selected = pager.settledPage }
    }
    val current = pager?.currentPage ?: selected
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        val titles = tabs.map { tab ->
            stringResource(when (tab) {
                Shelf.HISTORY -> R.string.libscope_history
                Shelf.FOLLOWING -> R.string.libscope_following
                Shelf.LIKES -> R.string.libscope_likes
                else -> tab.label
            })
        }
        LibraryTabs(titles, current) { index ->
            if (pager == null) selected = index
            else scope.launch { pager.scrollToPage(index) }
        }
        if (pager == null || owner == null) {
            SignedOut(site)
        } else shelves.SaveableStateProvider(owner) {
            HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { index ->
                // Pager precomposes intermediate pages. Only a settled tab should start its first request.
                val active = index == pager.settledPage
                var visited by rememberSaveable { mutableStateOf(false) }
                if (active && !visited) SideEffect { visited = true }
                if (active || visited) {
                    content(tabs[index], active)
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
            }
        }
    }
}

@Composable
private fun SignedOut(site: Site) {
    var login by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().testTag("library-signed-out-area"), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).testTag("library-sign-in-prompt").padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            BrandMark(site, size = 42)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.libscope_login, site.label), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(if (site == Site.R34) R.string.libscope_r34 else R.string.libscope_hanime),
                textAlign = TextAlign.Center)
            Spacer(Modifier.height(18.dp))
            Button(onClick = { login = true }) {
                Icon(Icons.Default.Login, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.account_login))
            }
        }
    }
    if (login) LoginDialog(site, { login = false }) { login = false }
}

// Save only the route, not artwork, videos or pending actions. The pager is keyed by account.
private val shelfChildSaver = androidx.compose.runtime.saveable.listSaver<CollectionItem?, String>(
    save = { item -> item?.let { listOf(it.id, it.name, it.path) }.orEmpty() },
    restore = { parts -> if (parts.size == 3) CollectionItem(parts[0], parts[1], parts[2]) else null },
)

@Composable
internal fun AccountShelf(api: AccountApi, shelf: Shelf, onVideo: (Video) -> Unit,
                          active: Boolean = true, cacheKey: ShelfKey? = null,
                          unfollow: suspend (CollectionItem) -> Unit = api::unfollow,
                          fetch: suspend (CollectionItem?, Int, String) -> Page = { item, page, sort ->
                              api.page(shelf, page, item, sort)
                          }) {
    if (shelf != Shelf.FOLLOWING && shelf != Shelf.PLAYLISTS) {
        Column(Modifier.fillMaxSize()) {
            ShelfContents(api, shelf, null, {}, onVideo, active, cacheKey) { page, sort -> fetch(null, page, sort) }
        }
        return
    }
    // Retain the directory request across detail visits, not the hidden UI or its focus.
    var child by rememberSaveable(api.site, shelf, stateSaver = shelfChildSaver) { mutableStateOf<CollectionItem?>(null) }
    val tasks = rememberTasks()
    val pages = rememberShelfPages(tasks, playlistSite = api.site.takeIf { shelf == Shelf.PLAYLISTS },
        cacheKey = cacheKey, active = active && child == null) {
        fetch(null, it, "latest")
    }
    val holder = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    BackHandler(active && child != null) { child = null }
    Column(Modifier.fillMaxSize()) {
        val item = child
        if (item == null) {
            holder.SaveableStateProvider("directory") {
                DirectoryNotices { notify ->
                    ShelfResults(api, shelf, null, PlaylistFilter(), false, {}, {
                        focus.clearFocus()
                        child = it
                    }, onVideo, tasks, pages, active, notify, unfollow = unfollow)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tool(Icons.AutoMirrored.Filled.ArrowBack, R.string.account_back) { child = null }
                Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ShelfContents(api, shelf, item, {}, onVideo, active, cacheKey) { page, sort -> fetch(item, page, sort) }
        }
    }
}

@Composable
internal fun DirectoryNotices(content: @Composable ((Int) -> Unit) -> Unit) {
    val notices = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = androidx.compose.ui.platform.LocalResources.current
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            content { label ->
                scope.launch {
                    notices.currentSnackbarData?.dismiss()
                    notices.showSnackbar(resources.getString(label))
                }
            }
        }
        SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
internal fun ShelfContents(api: AccountApi, shelf: Shelf, child: CollectionItem?,
                           open: (CollectionItem) -> Unit, onVideo: (Video) -> Unit,
                           active: Boolean = true, cacheKey: ShelfKey? = null,
                           fetch: suspend (Int, String) -> Page = { page, sort -> api.page(shelf, page, child, sort) }) {
    var filter by rememberSaveable(stateSaver = libraryFilterSaver) { mutableStateOf(PlaylistFilter()) }
    val translations = rememberTranslationQuery(filter.query)
    val history = api.site == Site.HANIME && shelf == Shelf.HISTORY
    val sort = if (history) filter.historySort else "latest"
    // Keep the selection outside the page cache so changing the server order preserves it.
    val order = if (history) filter.historyPageOrder else null
    key(order) {
        val tasks = rememberTasks()
        val initialFilter = when {
            !app().prefs.getBoolean("prefetch", true) -> null
            shelf == Shelf.FOLLOWING && child == null -> null
            shelf == Shelf.PLAYLISTS && (child == null || api.site == Site.R34) -> null
            history -> filter.historyLocalFilter()
            else -> filter
        }
        val query = cacheKey?.query(child, order)
        val queue = if (shelf == Shelf.PLAYLISTS && child != null && api.site == Site.R34) {
            rememberPlaylistQueue(query)
        } else null
        val pages = rememberShelfPages(tasks, initialFilter,
            playlistSite = api.site.takeIf { shelf == Shelf.PLAYLISTS && child == null },
            cacheKey = query, active = active, queue = queue, translations = translations) { fetch(it, sort) }
        ShelfResults(api, shelf, child, filter, history, { filter = it }, open, onVideo, tasks, pages, active,
            queue = queue, translations = translations)
    }
}

@Composable
private fun rememberShelfVideos(source: List<Video>, filter: PlaylistFilter, translations: TranslationQuery?): List<Video>? {
    // The unfiltered queue appends synchronously: PlaylistDialog observes its size and end together.
    if (!filter.active || source.isEmpty()) return source
    // A new input gets an empty state immediately, before the previous effect is cancelled.
    val result = remember(source, filter, translations) { mutableStateOf<List<Video>?>(null) }
    LaunchedEffect(result) {
        result.value = withContext(Dispatchers.Default) { filter.select(source, translations) }
    }
    return result.value
}

// Loading a form must not consume a failed directory read: cancelling it does not refresh.
internal fun Tasks.loadPlaylistForm(isolated: Tasks, load: suspend () -> Unit) {
    if (busy || isolated.busy) return
    if (canRetryRead) isolated.launchTask(load) else launchTask(load)
}

// No verified single-item delete on this site. Open the actual site history, not a local hide.
internal val LocalRuleHistoryPage = staticCompositionLocalOf<(() -> Unit)?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShelfResults(
    api: AccountApi, shelf: Shelf, child: CollectionItem?, filter: PlaylistFilter, history: Boolean,
    update: (PlaylistFilter) -> Unit, open: (CollectionItem) -> Unit, onVideo: (Video) -> Unit,
    tasks: Tasks, pages: ShelfPages, active: Boolean, notify: (Int) -> Unit = {}, queue: PlaylistQueue? = null,
    translations: TranslationQuery? = null,
    unfollow: suspend (CollectionItem) -> Unit = api::unfollow,
) {
    var editor by remember { mutableStateOf<Pair<CollectionItem?, PlaylistForm>?>(null) }
    var deletion by remember { mutableStateOf<CollectionItem?>(null) }
    var removal by remember { mutableStateOf<Video?>(null) }
    var webHistory by remember(pages) { mutableStateOf(false) }
    val manageHistory: (() -> Unit)? = if (api.site == Site.R34 && shelf == Shelf.HISTORY && active) {
        { webHistory = true }
    } else null
    if (webHistory && manageHistory != null) {
        OfficialPage(Site.R34, "/my/history/", login = false, dismiss = { webHistory = false }, done = {
            webHistory = false
            if (!tasks.busy) tasks.launchRead { pages.load(1) }
        })
    }
    val playlists = shelf == Shelf.PLAYLISTS
    val insidePlaylist = playlists && child != null
    val queuePlayback = queue != null
    val session = queue?.session
    val searchHint = when {
        queuePlayback -> R.string.libscope_rule_playlist_search
        insidePlaylist -> R.string.playlist_search
        shelf == Shelf.HISTORY -> R.string.libscope_search_history
        shelf == Shelf.FAVORITES -> R.string.libscope_search_favorites
        shelf == Shelf.LIKES -> R.string.libscope_search_likes
        shelf == Shelf.SAVED -> R.string.libscope_search_saved
        shelf == Shelf.FOLLOWING && child != null -> R.string.libscope_search_channel
        else -> null
    }
    val localFilter = if (history) filter.historyLocalFilter() else filter
    val prefetch = app().prefs.getBoolean("prefetch", true)
    val feedFilter = localFilter.takeIf { prefetch && searchHint != null && !queuePlayback }
    val page = pages.content
    val number = pages.number
    val end = pages.end
    val foreground = active && !webHistory && session == null && editor == null && deletion == null &&
        removal == null && pagingForeground()
    fun loadMore() {
        if (!foreground) return
        if (feedFilter == null) pages.requestNext(tasks) else pages.searchMore(tasks, feedFilter, translations)
    }
    val filtered = rememberShelfVideos(page.videos, localFilter, translations)
    // Translation updates may change the results while a filtered playlist is playing.
    val videos = session?.filteredVideos ?: filtered
    fun openQueue(video: Video) { queue?.open(video, videos.takeIf { filter.active }) }
    val gridState = rememberSaveableStateHolder()
    var pendingApply by remember { mutableStateOf<PlaylistFilter?>(null) }
    LaunchedEffect(pendingApply, localFilter, videos != null) {
        val applied = pendingApply ?: return@LaunchedEffect
        if (applied == localFilter && videos == null) return@LaunchedEffect
        pendingApply = null
        if (foreground && prefetch && applied == localFilter && videos != null && videos.size < 8) loadMore()
    }
    val canRemove = playlists || shelf in listOf(Shelf.FAVORITES, Shelf.LIKES, Shelf.SAVED) ||
        shelf == Shelf.HISTORY && api.site == Site.HANIME
    val refill = foreground && pages.needsRefill
    LaunchedEffect(refill, tasks.busy, tasks.error) {
        if (refill && !tasks.busy && tasks.error == 0) tasks.launchRead {
            if (pages.needsSubscriptionRefill) pages.refillSubscriptions() else pages.refillVideos()
        }
    }
    if (searchHint != null) {
        PlaylistSearch(filter, api.site == Site.R34, update,
            artist = child.takeIf { api.site == Site.HANIME && shelf == Shelf.FOLLOWING },
            ready = !videos.isNullOrEmpty() && !tasks.busy && !pages.needsRefill, hint = searchHint, history = history,
            onSubmit = { if (foreground) pages.searchMore(tasks, localFilter, translations) },
            onApply = { selected ->
                update(selected)
                val reload = history && selected.historyPageOrder != filter.historyPageOrder
                pendingApply = if (queuePlayback || reload || tasks.busy || pages.needsRefill) null
                    else if (history) selected.historyLocalFilter() else selected
            },
            play = if (queue != null) ({ videos?.firstOrNull()?.let(::openQueue) }) else null)
    }
    if (queue != null && session != null && videos != null && (number > 0 || tasks.error != 0)) {
        PlaylistDialog(videos, session.current, filter.queueComplete(end), { pages.load(pages.number + 1) },
            queue::close, title = child?.name.orEmpty(), queuePages = pages.takeUnless { filter.active },
            session = session)
    }
    val hanimeDirectory = playlists && child == null && api.site == Site.HANIME
    val ruleDirectory = playlists && child == null && api.site == Site.R34
    val editTasks = if (hanimeDirectory || ruleDirectory) rememberTasks() else tasks
    val directoryEnabled = !tasks.busy && !editTasks.busy
    fun editPlaylist(item: CollectionItem) {
        tasks.loadPlaylistForm(editTasks) { editor = item to api.editData(item) }
    }
    if (editTasks !== tasks && editTasks.error != 0) {
        LaunchedEffect(editTasks.error) {
            notify(editTasks.error)
            editTasks.error = 0
        }
    }
    if (ruleDirectory) {
        FilledTonalButton(onClick = { editor = null to PlaylistForm() }, enabled = directoryEnabled,
            modifier = Modifier.fillMaxWidth().padding(12.dp, 10.dp, 12.dp, 2.dp)) {
            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.account_new))
        }
    }
    val hanimeArtists = api.site == Site.HANIME && shelf == Shelf.FOLLOWING && child == null
    val subscriptionDirectory = shelf == Shelf.FOLLOWING && child == null
    val firstLoad = (searchHint != null || queuePlayback || hanimeDirectory || ruleDirectory || subscriptionDirectory) && page.empty &&
        (number == 0 || tasks.refreshing || tasks.error != 0 || refill)
    if (firstLoad && (tasks.busy || tasks.error == 0)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.testTag("shelf-loading"))
        }
        return
    }
    if (hanimeArtists && firstLoad && tasks.error == R.string.account_failure) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            OutlinedButton(onClick = { tasks.retryOr { tasks.launchRead(pages.pageRead(1, null)) } }) {
                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.account_failure), textAlign = TextAlign.Center)
            }
        }
        return
    }
    if (hanimeDirectory && page.empty && tasks.error == R.string.account_failure && tasks.canRetryRead) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.libscope_han_directory_error, stringResource(tasks.error)),
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { tasks.retryOr { tasks.launchRead(pages.pageRead(1, null)) } }) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.account_retry))
                }
            }
        }
        return
    }
    if (firstLoad && tasks.error == R.string.account_failure) {
        ShelfMessage(tasks.error, showIcon = true, retry = true, onContinue = {
            tasks.retryOr { tasks.launchRead(pages.pageRead(1, feedFilter, translations)) }
        })
        return
    }
    // An append retry belongs to the existing list. A failed refresh or mutation
    // must stay visible even if the user is still at the top of a long page.
    val appendFailed = pages.appending && !page.empty && tasks.error != 0 && tasks.canRetryRead
    val refreshPage: () -> Unit = { tasks.launchRead(pages.pageRead(1, feedFilter, translations)) }
    val appendStatus: @Composable () -> Unit = {
        if (appendFailed) {
            if (tasks.error == R.string.account_failure) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("shelf-append-error"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.shelf_append_failed), Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.error)
                    TextButton({ tasks.retryOr(refreshPage) }) { Text(stringResource(R.string.account_retry)) }
                }
            } else tasks.Status(api.site, refreshPage)
        }
    }
    if (editTasks !== tasks && editTasks.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (!appendFailed && !(tasks.busy && number > 0)) {
        tasks.Status(api.site, refreshPage)
    }
    val footer: @Composable () -> Unit = {
        if (appendFailed) {
            appendStatus()
        } else if (tasks.busy && !tasks.refreshing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (!end && !refill && tasks.error == 0 && number > 0) {
            PageBoundary(number, foreground) { loadMore() }
        }
    }
    PullToRefreshBox(isRefreshing = tasks.refreshing, onRefresh = {
        if (editTasks !== tasks && editTasks.busy) return@PullToRefreshBox
        val refresh = pages.pageRead(1, feedFilter, translations)
        tasks.launchRefresh {
            refresh()
        }
    }, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (subscriptionDirectory && page.empty && end && tasks.error == 0) {
                TopLazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Box(Modifier.fillMaxWidth().heightIn(min = 360.dp).padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.libscope_rule_no_subscriptions), textAlign = TextAlign.Center)
                        }
                    }
                }
            } else if (hanimeArtists) {
                HanimeArtists(pages, tasks, LayoutColumns.SUBSCRIPTIONS.read(app().prefs), open,
                    active && deletion == null, appendStatus) { deletion = it }
            } else if (subscriptionDirectory) {
                SubscriptionBrowser(pages, tasks, LayoutColumns.SUBSCRIPTIONS.read(app().prefs), open,
                    { deletion = it }, api.activityCache, active && deletion == null, avatars = app().subscriptionAvatars,
                    appendStatus = appendStatus) {
                    api.page(Shelf.FOLLOWING, 1, it).videos
                }
            } else if (hanimeDirectory && page.empty && tasks.error == 0) {
                ShelfMessage(R.string.libscope_han_directory_empty, showIcon = false)
            } else if (hanimeDirectory) {
                TopLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                    itemsIndexed(page.items, key = { _, item -> item.id }) { index, item ->
                        if (index > 0) Spacer(Modifier.height(8.dp))
                        DirectoryPlaylistCard(item, directoryEnabled, { open(item) },
                            { editPlaylist(item) }, { deletion = item })
                    }
                }
            } else if (ruleDirectory) {
                if (page.empty && tasks.error == 0) {
                    ShelfMessage(R.string.rule_directory_empty, showIcon = false)
                } else if (!page.empty) {
                    RulePlaylistDirectory(page.items, directoryEnabled, open,
                        edit = ::editPlaylist,
                        delete = { deletion = it })
                }
            } else if (page.empty && end && number > 0 && tasks.error == 0) {
                ShelfMessage(emptyVideoLabel(api.site, shelf), showIcon = !queuePlayback)
            } else if (videos == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.testTag("shelf-filtering"))
                }
            } else if (videos.isEmpty() && (filter.active && page.videos.isNotEmpty() || page.empty && !end && number > 0)) {
                if (appendFailed) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { appendStatus() }
                } else if (tasks.error == 0) {
                    if (end) ShelfMessage(R.string.libscope_filtered_empty, showIcon = !queuePlayback, filtered = true,
                        onContinue = { update(PlaylistFilter()) })
                    else {
                        // Keep paging even when no matching card can receive a scroll gesture.
                        // Changing/clearing the filter or leaving the shelf cancels the debounce.
                        if (foreground && !tasks.busy && !refill) LaunchedEffect(localFilter, number) {
                            kotlinx.coroutines.delay(350)
                            pages.requestNext(tasks)
                        }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(Modifier.size(24.dp))
                                Text(stringResource(R.string.libscope_loaded_empty), Modifier.padding(16.dp),
                                    textAlign = TextAlign.Center)
                                if (filter.active) TextButton(onClick = { update(PlaylistFilter()) }) {
                                    Text(stringResource(R.string.empty_clear_filters))
                                }
                            }
                        }
                    }
                }
            } else {
                val prefs = app().prefs
                val hidden = prefs.getBoolean("blurThumbnails", false)
                val preview = prefs.getBoolean("preview", true)
                var target by remember { mutableStateOf<Video?>(null) }
                val openVideo: (Video) -> Unit = { video ->
                    if (queue == null) onVideo(video) else if (!tasks.busy && !pages.needsRefill) openQueue(video)
                }
                CompositionLocalProvider(LocalRuleHistoryPage provides manageHistory) {
                    gridState.SaveableStateProvider("videos") {
                        ShelfVideoGrid(videos, LayoutColumns.VIDEO.read(prefs), hidden, preview, shelf,
                            openVideo, onVideo, { target = it }, queuePlayback = queuePlayback,
                            remove = if (canRemove && !tasks.busy && !pages.needsRefill) ({ removal = it }) else null,
                            onPlaylistRemoved = { video, id ->
                                if (queuePlayback && child?.id == id) pages.videoRemoved(video)
                            },
                            onNearEnd = {
                                if (session == null && target == null && removal == null) loadMore()
                            }, footer = footer)
                    }
                }
                target?.let { video ->
                    PreviewDialog(app(), video, { target = null }) { target = null; openVideo(video) }
                }
            }
        }
    }
    editor?.let { (item, form) ->
        PlaylistEditor(api, item, form, null, { editor = null }) {
            editor = null
            if (ruleDirectory) notify(if (item == null) R.string.rule_directory_created else R.string.rule_directory_updated)
            tasks.launchRead { pages.load(1) }
        }
    }
    deletion?.let { item ->
        val dismiss = { deletion = null }
        val confirm: () -> Unit = {
            deletion = null
            tasks.launchTask {
                if (playlists) {
                    api.deletePlaylist(item)
                    pages.content = page.copy(items = page.items - item)
                    if (ruleDirectory) notify(R.string.rule_directory_deleted)
                } else {
                    unfollow(item)
                    pages.subscriptionRemoved(item)
                }
            }
        }
        if (hanimeDirectory) {
            AlertDialog(onDismissRequest = dismiss,
                title = { Text(stringResource(R.string.libscope_han_directory_delete_title)) },
                text = { Text(stringResource(R.string.libscope_han_directory_delete_message, item.name)) },
                confirmButton = { Button(confirm) { Text(stringResource(R.string.libscope_han_directory_delete)) } },
                dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.feed_cancel)) } })
        } else if (ruleDirectory) {
            ConfirmRulePlaylistDelete(item.name, dismiss, confirm)
        } else if (subscriptionDirectory) {
            ConfirmRuleUnsubscribe(item.name, dismiss, confirm)
        } else {
            Confirm(if (playlists) R.string.account_delete else R.string.account_unfollow, item.name, dismiss, confirm)
        }
    }
    removal?.let { video ->
        Confirm(R.string.account_remove, video.title, { removal = null }) {
            removal = null
            tasks.launchTask {
                api.remove(shelf, child, video)
                pages.videoRemoved(video)
            }
        }
    }
}
