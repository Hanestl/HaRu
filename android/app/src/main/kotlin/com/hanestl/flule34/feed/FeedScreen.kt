@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.hanestl.flule34.feed

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.account.LoginDialog
import com.hanestl.flule34.account.VerificationDialog
import com.hanestl.flule34.account.followingVideos
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.FeedPage
import com.hanestl.flule34.network.LoadIssue
import androidx.compose.material.icons.outlined.Brush
import com.hanestl.flule34.translate.TranslatedText
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit
import com.hanestl.flule34.translate.normalize
import com.hanestl.flule34.translate.rememberTranslationQuery

@Composable
internal fun SearchSites(state: FeedState, site: Site) {
    ChannelTabs(Site.entries.map { it.label }, site.ordinal) { index ->
        val target = Site.entries[index]
        if (site != target) state.changeSearchSite(target)
    }
}

@Composable
internal fun rememberFeedBack(state: FeedState, onExit: (() -> Unit)? = null): () -> Unit {
    val nested = state.search || state.discovery || state.collection != null
    val focus = LocalFocusManager.current
    val hide = LocalHideBottomBar.current
    DisposableEffect(hide, nested) {
        if (nested) hide(true)
        onDispose { if (nested) hide(false) }
    }
    val back: () -> Unit = {
        focus.clearFocus()
        if (onExit != null && !state.discovery && (state.collection == null || !state.search)) onExit() else state.back()
    }
    BackHandler(enabled = nested || onExit != null, onBack = back)
    return back
}

@Composable
internal fun rememberFeedState(
    homeSite: Site, owners: Map<Site, String?>, initialKind: String = "", initialQuery: String = "",
): FeedState {
    if (initialKind.isEmpty() && initialQuery.isEmpty()) LocalHomeFeeds.current[homeSite]?.let { return it }
    // Only the channel strip survives sign-in. Keep queries and timelines scoped to their owners.
    val navigation: HomeNavigation = viewModel(key = "channels:$homeSite:$initialKind:$initialQuery") { HomeNavigation() }
    return viewModel(key = "feed:$homeSite:$owners:$initialKind:$initialQuery") { FeedState(navigation.channels) }
}

@Composable
internal fun rememberFeedVerification(site: Site): (() -> Unit) -> Unit {
    var resume by remember(site) { mutableStateOf<(() -> Unit)?>(null) }
    resume?.let { task ->
        VerificationDialog(site, onDismiss = { resume = null }, onVerified = {
            if (resume === task) {
                resume = null
                task()
            }
        })
    }
    return { task -> resume = task }
}

@Composable
fun FeedScreen(
    homeSite: Site, onVideo: (Video) -> Unit, initialQuery: String = "", initialKind: String = "",
    initialCollection: DiscoveryItem? = null, onExit: (() -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext as HaruApp
    val prefs = app.prefs
    val values = rememberPreferenceValues(prefs, UiSettings.feed)
    val owners = remember(values) {
        Site.entries.associateWith { it.searchOwner(values["account_${it.name}_id"] as? String) }
    }
    val state = rememberFeedState(homeSite, owners, initialKind, initialQuery)
    if (homeSite == Site.R34 && initialQuery.isBlank() && initialCollection == null) {
        val orientation = ContentOrientation.from(values["defaultOrientation"] as? String)
        if (!state.initialized) state.syncHomeOrientation(orientation)
        LaunchedEffect(state, orientation) { state.syncHomeOrientation(orientation) }
    }
    val site = state.searchSite ?: homeSite
    val user = owners[site]
    val privateMode = values[PRIVATE_MODE] == true
    val historyOwner = site.historyOwner(user, values[SAVE_GUEST_SEARCH] == true, privateMode)
    LaunchedEffect(state, state.pendingSelection) { state.settleChannel() }
    LaunchedEffect(site) {
        if (prefs.getString("site", null) != site.id) prefs.edit { putString("site", site.id) }
    }
    key(state, site) {
        val channels = homeChannels(site)
        if (!state.initialized) {
            state.initialized = true
            if (initialCollection != null) state.open(initialCollection)
            else if (initialQuery.isNotBlank()) {
                val target = detailSearch(homeSite, initialKind, initialQuery)
                state.search = true
                state.searchFilters = target.filters
                state.commitSearch(target.query)
            }
        }
        var sheet by remember(state.index) { mutableStateOf(false) }
        val verify = rememberFeedVerification(site)
        val focus = LocalFocusManager.current
        val scope = rememberCoroutineScope()
        val item = state.collection
        val searching = state.search && item == null
        val discovering = state.discovery && item == null
        val channel = if (!searching && !discovering && item == null) channels[state.index] else null
        val filters = when {
            item != null -> state.collectionFilters
            searching -> state.searchFilters
            channel?.following == true -> Filters()
            else -> state.filters
        }
        val listing = if (item != null) state.collectionListing(site)
            else Listing(site, channel, if (searching) state.query else "", filters, "")
        val generation = state.generations?.collectAsState()?.value
        fun recordHistory(query: String) {
            val owner = historyOwner ?: return
            if (!shouldSaveHistory(owner, prefs.canSaveSearch(site, owner), query)) return
            scope.launch {
                try {
                    app.store.recordSearch(query, owner) { prefs.canSaveSearch(site, owner) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Search results remain available if the local database is unavailable.
                }
            }
        }
        fun submit(text: String) {
            if (!state.commitSearch(text)) return
            focus.clearFocus()
            recordHistory(state.query)
        }
        val back = rememberFeedBack(state, onExit)
        val columns = LayoutColumns.VIDEO.resolve(values[LayoutColumns.VIDEO.key])
        val hidden = values["blurThumbnails"] == true
        val preview = values["preview"] != false
        val prefetch = values["prefetch"] != false
        val results: @Composable (Listing, Timeline) -> Unit = { request, page ->
            val category = request.channel
            key(page) {
                VideoTimeline(app, state, site, channels, request, page, onVideo,
                    columns = columns,
                    hidden = hidden,
                    preview = preview,
                    prefetch = prefetch,
                    onVerify = { verify(page.retryAfterVerification()) },
                    emptyMessage = when {
                        searching -> R.string.feed_search_empty
                        item?.kind == "channel" -> R.string.feed_collection_empty
                        item != null -> R.string.feed_collection_filtered_empty
                        category == null -> R.string.feed_empty
                        category.following && site == Site.HANIME -> R.string.feed_han_following_empty
                        category.following -> R.string.feed_rule_following_empty
                        site == Site.HANIME -> R.string.feed_channel_empty
                        else -> R.string.feed_empty
                    })
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (discovering && state.ranking == RankingRoute.Menu) {
                RankingsPage(state, back)
                return@Column
            }
            if (channel != null) {
                HomeChannelPager(state, site, channels, openFilters = { sheet = true }) { request ->
                    if (request.channel?.following == true && user.isNullOrBlank()) {
                        FollowingSignedOut(site) {}
                    } else {
                        results(request, remember(request, privateMode, generation) { state.timeline(request) })
                    }
                }
                return@Column
            }
            val openTag = rememberLocalTagAction(state, site, ::submit) { app.api.suggestions(it, "tag") }
            val openCategory = rememberLocalTagAction(state, site, ::submit, "category") {
                app.api.suggestions(it, "category")
            }
            SearchHeader(state, site, filters, back, { sheet = true }, ::submit) { draft ->
                SearchAutocomplete(app, state, site, draft, ::submit, verify, onVideo, openTag,
                    openCategory = openCategory)
            }
            if (state.hasCollectionConditions) {
                CollectionConditions(state)
            } else if (filters.count > 0 && !discovering && item?.kind != "channel") {
                ActiveFilters(filters) {
                    if (item != null) state.collectionFilters = it else state.applySearchFilters(it)
                }
            }
            if (searching) SearchScopes(state, site)
            when {
                discovering -> Directory(app, state, site, verify)
                searching && !state.hasResults -> SearchLanding(state, site, historyOwner, ::submit, verify,
                    privateMode = privateMode,
                    loadHistory = app.store::searchHistory, delete = app.store::deleteSearch, clear = app.store::clearSearchHistory,
                    popular = { app.api.directory("tag") })
                searching && state.scope !in listOf("", "video") -> SearchSuggestions(state, verify, app.api::suggestions)
                else -> {
                    if (searching && site == Site.R34 && suggestionReady(state.query) && state.scope.isBlank()) {
                        SearchSuggestions(state, verify, app.api::suggestions)
                    }
                    val timeline = if (searching) state.searchTimeline else remember(listing, generation) { state.timeline(listing) }
                    results(listing, timeline)
                }
            }
        }
        if (sheet) FilterSheet(site, filters, { sheet = false }) { chosen ->
            sheet = false
            when {
                item != null -> state.collectionFilters = chosen
                searching -> {
                    focus.clearFocus()
                    state.confirmSearchFilters(chosen)?.let(::recordHistory)
                }
                else -> state.filters = chosen
            }
        }
    }
}

@Composable
internal fun homeChannels(site: Site): List<Channel> {
    val locale = language()
    return if (site == Site.HANIME) hanimeChannels(locale, stringResource(R.string.feed_following)) else listOf(
        Channel("following", "1", stringResource(R.string.feed_following)), Channel("path", "/latest-updates/", stringResource(R.string.feed_latest)),
        Channel("path", "/most-popular/", stringResource(R.string.feed_popular)), Channel("path", "/top-rated/", stringResource(R.string.feed_rated))
    )
}

@Composable
internal fun HomeChannelPager(
    state: FeedState, site: Site, channels: List<Channel>, openFilters: () -> Unit,
    content: @Composable (Listing) -> Unit,
) {
    // Restore the committed channel, never an intermediate offset from a previous owner or search.
    val pager = remember(state, site, channels.size) { PagerState(currentPage = state.index) { channels.size } }
    val scope = rememberCoroutineScope()
    var animation by remember(pager) { mutableStateOf<Job?>(null) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { state.selectChannel(site, it) }
    }
    Column(Modifier.fillMaxSize()) {
        HomeHeader(state, site, channels, pager = pager, chooseChannel = { page ->
            animation?.cancel()
            animation = scope.launch { pager.animateScrollToPage(page) }
        }, openFilters = openFilters)
        HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { page ->
            // Two pages can be visible simultaneously. Never bind either to the other page’s filters.
            val channel = channels[page]
            val filters = if (channel.following) Filters() else state.filtersFor(page)
            val update: (Filters) -> Unit = { state.updateFilters(page, it) }
            Column(Modifier.fillMaxSize()) {
                if (site == Site.R34 && !channel.following) HomeRanges(filters, update)
                val onlyQuick = site == Site.R34 && filters.entities.isEmpty() &&
                    filters.fields.keys.all { it in quickFilterKeys }
                if (filters.count > 0 && !onlyQuick) ActiveFilters(filters, update)
                content(state.homeListing(site, channel, page))
            }
        }
    }
}

@Composable
internal fun FollowingSignedOut(site: Site, modifier: Modifier = Modifier, onLoggedIn: () -> Unit) {
    var login by remember(site) { mutableStateOf(false) }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.verticalScroll(rememberScrollState()).padding(28.dp)) {
            Icon(Icons.Default.NotificationsNone, null, Modifier.size(52.dp))
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.feed_home_following), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            if (site == Site.R34) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.feed_home_following_detail), textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(20.dp))
            Button(onClick = { login = true }) {
                Icon(Icons.Default.Login, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.account_login))
            }
        }
    }
    if (login) LoginDialog(site, onDismiss = { login = false }, onLoggedIn = { login = false; onLoggedIn() })
}

@Composable
internal fun HomeHeader(
    state: FeedState, site: Site, channels: List<Channel>,
    pager: PagerState? = null,
    chooseChannel: (Int) -> Unit = { state.selectChannel(site, it) }, openFilters: () -> Unit,
) {
    val channel = channels[state.index]
    var menu by remember(site, state.index) { mutableStateOf(false) }
    val discover = stringResource(R.string.feed_discover)
    val filter = stringResource(R.string.feed_filter)
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp)) {
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).combinedClickable(
                role = androidx.compose.ui.semantics.Role.Button,
                onClick = { state.search = true; state.typing = true },
                onLongClickLabel = if (channel.following) discover else "$discover, $filter",
                onLongClick = { menu = true },
            ).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Search, stringResource(R.string.feed_search))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.feed_home_hint), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(discover) }, leadingIcon = { Icon(Icons.Default.Explore, null) },
                onClick = { menu = false; state.discovery = true })
            if (!channel.following) DropdownMenuItem(text = { Text(filter) },
                leadingIcon = { Icon(Icons.Default.Tune, null) }, onClick = { menu = false; openFilters() })
        }
    }
    ChannelTabs(channels.map { it.title }, state.index, home = site, scroll = state.channelScroll,
        pager = pager, choose = chooseChannel)
}

@Composable
internal fun SearchHeader(
    state: FeedState, site: Site, filters: Filters, back: () -> Unit, openFilters: () -> Unit,
    submit: (String) -> Unit, autocomplete: @Composable (String) -> Unit,
) {
    LaunchedEffect(state) { state.restoreSearchOnEntry() }
    val item = state.collection
    val searching = state.search && item == null
    val discovering = state.discovery && item == null
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.feed_back))
        }
        val title = when {
            discovering && state.ranking == RankingRoute.Artists -> R.string.feed_ranking
            discovering -> R.string.feed_discover
            else -> R.string.feed_search
        }
        val titleModifier = Modifier.weight(1f).padding(start = 8.dp)
        if (item == null || item.kind !in setOf("tag", "category", "model", "channel")) {
            Text(item?.title ?: stringResource(title), titleModifier, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            CollectionTitle(item, site, app().prefs.getBoolean("blurThumbnails", false), titleModifier)
        }
        if (item?.kind == "channel") ChannelCollectionSort(state)
        else if (!discovering) FilterAction(filters, open = { focus.clearFocus(); openFilters() },
            collection = state.hasCollectionConditions)
    }
    if (discovering && site == Site.R34) {
        val artists = state.ranking == RankingRoute.Artists
        val title = if (artists) stringResource(R.string.feed_ranking) else kindLabel(state.directory)
        val hint = if (!artists && state.directory == "channel") R.string.feed_directory_filter_loaded
            else R.string.feed_directory_search_all
        val directory = state.directory
        key(directory, artists) {
            Box(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp)) {
                SearchField(if (artists) state.artistText else state.directoryText, stringResource(hint, title),
                    Modifier.fillMaxWidth(), clearLabel = null,
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })) { text ->
                    if (artists) state.artistText = text
                    else if (state.directory == directory) state.directoryText = text
                }
            }
        }
        return
    }
    if (searching || discovering) {
        val requester = remember { FocusRequester() }
        val value = if (discovering) state.directoryText else state.input
        fun edit(text: String) {
            if (discovering) {
                if (site == Site.HANIME && state.directoryText != text) state.hanDirectoryScroll.requestScrollToItem(0)
                state.directoryText = text
            } else { state.input = text; state.typing = true }
        }
        OutlinedTextField(value, ::edit, Modifier.fillMaxWidth()
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp).focusRequester(requester)
            .onFocusChanged { focused = it.isFocused },
            singleLine = true, leadingIcon = { Icon(Icons.Default.Search, null) },
            placeholder = { Text(stringResource(if (discovering) R.string.feed_discover else R.string.feed_home_hint),
                maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = {
                Row {
                    if (value.isNotEmpty()) IconButton(onClick = { edit(""); requester.requestFocus() }) {
                        Icon(Icons.Default.Clear, stringResource(R.string.feed_clear))
                    }
                    if (searching) IconButton(onClick = { submit(value) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.feed_search))
                    }
                }
            }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (searching) submit(value) else focus.clearFocus() }))
        if (searching && state.typing) LaunchedEffect(Unit) { requester.requestFocus() }
    }
    if (searching) {
        SearchSites(state, site)
        val text = state.input.trim()
        if (focused && text.isNotEmpty()) autocomplete(text)
    }
}

@Composable
internal fun SearchScopes(state: FeedState, site: Site) {
    if (!state.hasResults) return
    val kinds = if (site == Site.HANIME) listOf("", "video") else listOf("", "video", "tag", "model", "category")
    val labels = listOf(stringResource(R.string.feed_overview), stringResource(R.string.feed_videos),
        stringResource(R.string.feed_tag), stringResource(R.string.feed_model), stringResource(R.string.feed_category))
    ChannelTabs(labels.take(kinds.size), kinds.indexOf(state.scope)) { state.scope = kinds[it] }
}

@Composable
private fun ChannelCollectionSort(state: FeedState) {
    val focus = LocalFocusManager.current
    var expanded by remember(state.collection) { mutableStateOf(false) }
    val current = state.collectionFilters.fields["sort_by"]
    Box {
        IconButton(onClick = { focus.clearFocus(); expanded = true }) {
            Icon(Icons.Default.MoreVert, stringResource(R.string.feed_sort))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            channelSortOptions.forEach { (key, label) ->
                val active = current == key
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    modifier = Modifier.semantics { selected = active }.background(
                        if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    onClick = {
                        expanded = false
                        state.collectionFilters = Filters().set("sort_by", key)
                    },
                )
            }
        }
    }
}

@Composable
private fun FilterAction(filters: Filters, open: () -> Unit, collection: Boolean = false) {
    IconButton(onClick = open) {
        BadgedBox(badge = {
            if (collection) {
                if (filters.count > 1) Badge { Text(filters.count.toString()) }
            } else if (filters.count > 0) Badge()
        }) {
            Icon(Icons.Default.Tune, stringResource(R.string.feed_filter))
        }
    }
}

@Composable
internal fun ChannelTabs(
    labels: List<String>, index: Int, home: Site? = null,
    scroll: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    pager: PagerState? = null,
    choose: (Int) -> Unit,
) {
    var previous by remember(scroll) { mutableIntStateOf(index) }
    LaunchedEffect(scroll, index) {
        if (home != null) {
            // A return from search restores the exact strip offset; only a new selection may move it.
            if (previous == index) return@LaunchedEffect
            previous = index
            val layout = scroll.layoutInfo
            val tab = layout.visibleItemsInfo.firstOrNull { it.index == index }
            if (tab == null || tab.offset < 0 || tab.offset + tab.size > layout.viewportEndOffset - layout.afterContentPadding) {
                scroll.animateScrollToItem(index)
            }
            return@LaunchedEffect
        }
        if (scroll.layoutInfo.visibleItemsInfo.none { it.index == index } || scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index == index) {
            scroll.animateScrollToItem((index - 1).coerceAtLeast(0))
        }
    }
    LazyRow(state = scroll, modifier = Modifier.fillMaxWidth().heightIn(min = when (home) {
        Site.HANIME -> 52.dp
        Site.R34 -> 56.dp
        null -> 48.dp
    }),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, if (home == Site.R34) Alignment.CenterHorizontally else Alignment.Start),
        contentPadding = PaddingValues(horizontal = if (home == Site.R34) 12.dp else 16.dp)) {
        items(labels.size) { i ->
            if (pager != null) {
                PagerChannelChip(pager, i, index == i, labels[i]) { choose(i) }
            } else FilterChip(index == i, { choose(i) }, label = { Text(labels[i], maxLines = 1) },
                leadingIcon = if (home == null && index == i) {
                    { Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }
                } else null)
        }
    }
}

@Composable
private fun PagerChannelChip(pager: PagerState, page: Int, selected: Boolean, label: String, onClick: () -> Unit) {
    // Only the visible pair changes color. Selection and filters still commit on settledPage.
    val fraction by remember(pager, page) {
        derivedStateOf { (1f - abs(pager.getOffsetDistanceInPages(page))).coerceAtLeast(0f) }
    }
    val defaults = FilterChipDefaults.filterChipColors()
    val fill = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = MaterialTheme.colorScheme.secondaryContainer.alpha * fraction)
    val text = lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onSecondaryContainer, fraction)
    val outline = MaterialTheme.colorScheme.outlineVariant
    FilterChip(selected, onClick, label = { Text(label, maxLines = 1) },
        colors = defaults.copy(containerColor = fill, selectedContainerColor = fill,
            labelColor = text, selectedLabelColor = text),
        border = BorderStroke(1.dp, outline.copy(alpha = outline.alpha * (1f - fraction))))
}

@Composable
internal fun VideoTimeline(
    app: HaruApp, state: FeedState, site: Site, channels: List<Channel>, listing: Listing, timeline: Timeline,
    onVideo: (Video) -> Unit, columns: Int, hidden: Boolean, preview: Boolean, prefetch: Boolean, onVerify: () -> Unit,
    emptyMessage: Int = R.string.feed_empty,
    fetch: (suspend (Int) -> List<Video>)? = null,
) {
    val localSearch = if (listing.query.isNotBlank()) rememberLocalSearch(app) else null
    val searchResults = state.searchResults
    val names = if (site == Site.R34 && listing.query.isNotBlank()) rememberTranslationQuery(listing.query) else null
    val fetchPage: suspend (Int) -> FeedPage = { page ->
        when {
            fetch != null -> FeedPage(fetch(page))
            listing.channel?.following == true -> FeedPage(followingVideos(app, site, page))
            else -> listing.loadFeedResult(page, { localSearch?.matchingTitles(site, it).orEmpty() },
                timeline.reverseSearch, { localSearch?.directAliases(site, it).orEmpty() }, { original ->
                    val kind = names?.directoryKind(site, original)
                    if (kind == null) null else reverseSearchSlots.withPermit {
                        searchResults.lookup(original, kind, app.api::suggestions).firstOrNull {
                            it.kind == kind && normalize(it.title) == normalize(original)
                        }
                    }
                }, onDirect = { videos ->
                    if (timeline.next == 1 && timeline.videos.isEmpty()) timeline.videos = videos
                }, fetch = app.api::feedPage)
        }
    }
    val channel = listing.channel
    val grid = timeline.grid
    var target by remember { mutableStateOf<Video?>(null) }
    val hanHome = site == Site.HANIME && channel != null && !channel.following && listing.filters.count == 0
    // Cached rows can render immediately; defer all channel network work together.
    val pending = channel != null && (state.channelPending || channels.getOrNull(state.index) != channel)
    val staleHead = if (!pending && timeline.videos.isEmpty()) timeline.expiredPreview() else null
    // Recompose at the hard deadline even if the request stalls or the user stays offline.
    var expired by remember(staleHead?.saved) { mutableStateOf(false) }
    LaunchedEffect(staleHead?.saved) {
        if (staleHead != null) {
            delay((staleHead.saved + HOME_PREVIEW_LIFETIME - System.currentTimeMillis()).coerceAtLeast(0L))
            expired = true
        }
    }
    val previous = staleHead?.takeUnless { expired }
    val stale = previous != null
    val rows = previous?.content?.videos ?: timeline.videos
    LaunchedEffect(hanHome, pending) {
        if (!pending && !stale && hanHome && timeline.next == 1 && state.seeds.isEmpty()) {
            val sections = runCatching { app.api.homeSections() }.getOrNull() ?: return@LaunchedEffect
            ensureActive()
            state.seeds = sections.associate { normalizeSection(it.title) to it.videos }
        }
    }
    LaunchedEffect(state.seeds) {
        if (hanHome && !stale && timeline.next == 1 && timeline.videos.isEmpty()) {
            timeline.videos = state.seeds[channel?.value].orEmpty().distinctBy { it.identity() }
        }
    }
    val threshold = with(LocalDensity.current) { if (prefetch) 800.dp.roundToPx() else 1 }
    val canPage = !pending && target == null && pagingForeground()
    LaunchedEffect(timeline, timeline.retry, pending, threshold, localSearch?.language, canPage) {
        if (!canPage || timeline.failed != 0) return@LaunchedEffect
        if (timeline.refresh || timeline.next == 1 || timeline.expiredAtTop()) {
            timeline.loadPage(1, prefetch, fetchPage)
        } else if ((timeline.pending || prefetch && timeline.needsPrefetchFill) && timeline.more) {
            timeline.loadPage(timeline.next, prefetch, fetchPage)
        }
        // Scrolling forward may start an early read. The visible footer handles short pages.
        if (!prefetch) return@LaunchedEffect
        var previous = grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset
        snapshotFlow { grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset }.collect { position ->
            val forward = position.first > previous.first ||
                (position.first == previous.first && position.second > previous.second)
            previous = position
            if (!forward || !timeline.more || timeline.failed != 0 || timeline.pending) return@collect
            val indicator = grid.scrollIndicatorState ?: return@collect
            if (indicator.contentSize - indicator.viewportSize - indicator.scrollOffset < threshold) {
                timeline.loadPage(timeline.next, fetchPage)
            }
        }
    }
    val refreshFailure = timeline.failed == 1 && rows.isNotEmpty()
    val canVerify = timeline.issue == LoadIssue.VERIFY || site == Site.HANIME && timeline.issue == LoadIssue.GENERIC
    val retry = { timeline.request(false) }
    Column(Modifier.fillMaxSize()) {
        if (refreshFailure) {
            RefreshFailure(timeline.issue, if (canVerify) onVerify else null, retry)
        } else if (stale) {
            Text(stringResource(R.string.feed_previous_content), Modifier.padding(16.dp, 6.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (timeline.busy && !timeline.refresh) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (rows.isEmpty() && timeline.failed == 0 && (timeline.busy || timeline.next == 1 || timeline.pending)) {
            LoadingVideoGrid(columns, Modifier.fillMaxSize())
        } else TimelineGrid(timeline, rows, refreshFailure || stale, columns, hidden, preview, emptyMessage, canPage,
            onVideo, { target = it }, if (canVerify) onVerify else null, retry)
    }
    target?.let { video -> PreviewDialog(app, video, { target = null }) { target = null; onVideo(video) } }
}

@Composable
private fun TimelineGrid(
    timeline: Timeline, rows: List<Video>, hideFooter: Boolean, columns: Int, hidden: Boolean, preview: Boolean,
    emptyMessage: Int, canPage: Boolean, onVideo: (Video) -> Unit, onPreview: (Video) -> Unit,
    onVerify: (() -> Unit)?, retry: () -> Unit,
) {
    val grid = timeline.grid
    PullToRefreshBox(timeline.refresh, { timeline.request(true) }, Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val viewportHeight = (maxHeight - 8.dp).coerceAtLeast(0.dp)
            LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(columns), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = if (columns == 2) 4.dp else 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalItemSpacing = 6.dp) {
                items(rows.size, key = { "video:" + rows[it].identity() }, contentType = { "video" }) { index ->
                    val video = rows[index]
                    FeedTile(video, hidden, preview, { onVideo(video) }, { onPreview(video) }, compact = columns == 2, onVideo = onVideo)
                }
                if (!hideFooter) item(key = "footer", contentType = "footer", span = StaggeredGridItemSpan.FullLine) {
                    val empty = rows.isEmpty()
                    Column(Modifier.fillMaxWidth().then(if (empty) Modifier.heightIn(min = viewportHeight) else Modifier)
                        .padding(vertical = 16.dp), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        when {
                            timeline.failed != 0 -> {
                                if (empty) Icon(Icons.Default.CloudOff, null, Modifier.size(48.dp).padding(bottom = 8.dp))
                                Text(stringResource(timeline.issue.messageId), Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row {
                                    TextButton(onClick = retry) { Text(stringResource(R.string.feed_retry)) }
                                    if (onVerify != null) {
                                        TextButton(onClick = onVerify) { Text(stringResource(R.string.feed_verify)) }
                                    }
                                }
                            }
                            timeline.busy || timeline.next == 1 -> CircularProgressIndicator(Modifier.size(if (empty) 40.dp else 24.dp))
                            empty && !timeline.more -> {
                                Icon(Icons.Default.VideoLibrary, null, Modifier.size(48.dp))
                                Spacer(Modifier.height(12.dp))
                                Text(stringResource(emptyMessage), Modifier.padding(horizontal = 16.dp), textAlign = TextAlign.Center)
                            }
                            !timeline.more -> Text(stringResource(R.string.feed_end), style = MaterialTheme.typography.labelMedium)
                            else -> PageBoundary(timeline.next, canPage && !timeline.pending) {
                                if (!timeline.busy && timeline.failed == 0 && timeline.more && !timeline.pending) {
                                    timeline.request(false)
                                }
                            }
                        }
                    }
                }
            }
        }
        ScrollToTop(grid.scrollIndicatorState) { grid.animateScrollToItem(0) }
    }
}

@Composable
internal fun CollectionTitle(item: DiscoveryItem, site: Site, hidden: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (!hidden && item.thumbnail.isNotBlank()) {
            SiteAvatar(site, item.thumbnail, 34, Icons.Outlined.Brush)
            Spacer(Modifier.width(10.dp))
        }
        ProvideTextStyle(MaterialTheme.typography.titleLarge) {
            TranslatedText(item.title, Modifier.weight(1f, fill = false), maxLines = 2, site = site, kind = item.kind)
        }
    }
}
