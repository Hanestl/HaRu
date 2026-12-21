package com.hanestl.flule34

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.CloudOff
import com.hanestl.flule34.downloads.downloadable
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.ThumbUpAlt
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.hanestl.flule34.player.PlayerCollapseState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.staggeredgrid.*
import com.hanestl.flule34.feed.FeedTile
import com.hanestl.flule34.feed.PreviewDialog
import com.hanestl.flule34.feed.searchMetadata
import com.hanestl.flule34.player.PlaybackPauseHandle
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import org.json.JSONArray
import com.hanestl.flule34.player.VideoPlayer
import com.hanestl.flule34.player.LocalPlayerStartupTime
import com.hanestl.flule34.storage.storageId
import com.hanestl.flule34.account.*
import com.hanestl.flule34.downloads.DownloadButton
import com.hanestl.flule34.storage.LibraryPicker
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.network.LoadIssue
import com.hanestl.flule34.network.loadIssue
import com.hanestl.flule34.translate.TranslatedText
import kotlinx.coroutines.CancellationException

internal fun Video.encode() = JSONArray(listOf(site.name, id, title, url, thumbnail, duration, author, views, preview,
    rating, ratingVotes, publishedLabel)).toString()
internal fun decodeVideo(data: String) = JSONArray(data).run {
    Video(Site.valueOf(getString(0)), getString(1), getString(2), getString(3), getString(4),
        getString(5), getString(6), getString(7), getString(8),
        optInt(9, -1).takeIf { it in 0..100 }, optInt(10, -1).takeIf { it >= 0 }, optString(11, ""))
}

@Composable
fun VideoGrid(videos: List<Video>, onVideo: (Video) -> Unit, modifier: Modifier = Modifier) {
    VideoMasonry(videos, LayoutColumns.VIDEO.read(app().prefs), modifier) { video, compact ->
        Column(Modifier.clickable { onVideo(video) }) {
            Cover(video, Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            TranslatedText(video.title, maxLines = if (compact) Int.MAX_VALUE else 2,
                video = video, onClick = { onVideo(video) })
        }
    }
}

@Composable
internal fun Cover(video: Video, modifier: Modifier) {
    Box(modifier.aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp))) {
        VideoCoverImage(video, Modifier.matchParentSize())
        if (video.duration.isNotBlank()) Text(video.duration,
            Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color.Black.copy(alpha = .66f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
            color = Color.White, style = MaterialTheme.typography.labelSmall)
        InvalidBadge(video, Modifier.align(Alignment.TopStart))
    }
}

@Composable
fun VideoRow(video: Video, onVideo: (Video) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clickable { onVideo(video) }.padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Cover(video, Modifier.fillMaxWidth(.38f))
        Column(Modifier.weight(1f)) {
            TranslatedText(video.title, maxLines = 2, video = video, onClick = { onVideo(video) })
            Text(listOf(video.author, video.views).filter(String::isNotBlank).joinToString(" · "),
                maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DetailRequest(
    video: Video, back: () -> Unit, cached: () -> Detail?, load: suspend (refresh: Boolean) -> Detail,
    content: @Composable (Detail, @Composable () -> Unit) -> Unit,
) {
    val unavailable = isUnavailable(video)
    var detail by remember(video) { mutableStateOf(if (unavailable) null else cached()) }
    var issue by remember(video) { mutableStateOf<LoadIssue?>(null) }
    var verify by remember(video) { mutableStateOf(false) }
    var retry by remember(video) { mutableIntStateOf(0) }
    var checking by remember(video) { mutableStateOf(true) }
    val retryLoad: () -> Unit = {
        if (!checking && (issue != null || unavailable)) {
            checking = true
            issue = null
            retry++
        }
    }
    LaunchedEffect(video, retry) {
        if (retry == 0 && unavailable) {
            checking = false
            return@LaunchedEffect
        }
        try { detail = load(retry != 0 || unavailable) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            issue = e.loadIssue()
            verify = detail == null && issue == LoadIssue.VERIFY
        } finally {
            checking = false
        }
    }
    if (verify) VerificationDialog(video.site, { verify = false }, { verify = false; retryLoad() })
    val data = detail
    val failure = issue
    if (unavailable) {
        InvalidDetail(video, if (checking) null else failure ?: LoadIssue.GENERIC, back, retryLoad, { verify = true })
        return
    }
    val startedAt = remember(video, retry) { android.os.SystemClock.elapsedRealtime() }
    CompositionLocalProvider(LocalPlayerStartupTime provides startedAt) {
        if (data == null) {
            if (failure == null) DetailLoading(video, back) else DetailLoadError(failure.messageId, back, retryLoad)
        } else content(data) {
            if (failure != null) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("detail-refresh-error")) {
                com.hanestl.flule34.feed.RetryLine(failure, { verify = true }, retryLoad)
            }
        }
    }
}

@Composable
internal fun VideoDetail(video: Video, open: (Video) -> Unit, back: () -> Unit,
                         openUploader: (Uploader) -> Unit, openCollection: (DiscoveryItem) -> Unit,
                         search: (String, String) -> Unit) {
    val app = app()
    // Per navigation entry: preloading, recomposition, rotation and popping back are not new visits.
    var entered by rememberSaveable(video.site, video.id) { mutableStateOf(false) }
    LaunchedEffect(video.site, video.id) {
        if (entered) return@LaunchedEffect
        entered = true
        if (!app.prefs.canRecordVisit()) return@LaunchedEffect
        try {
            app.store.recordVisit(video) { app.prefs.canRecordVisit() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A local history failure must not prevent opening the video.
        }
    }
    DetailRequest(video, back, cached = { app.api.cachedDetail(video) }, load = { refresh ->
        if (refresh) app.api.refreshDetail(video) else app.api.detail(video)
    }) { data, feedback ->
        VideoDetailContent(video, data, open, back, openUploader, openCollection, search, feedback)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoDetailContent(
    video: Video, data: Detail, open: (Video) -> Unit, back: () -> Unit,
    openUploader: (Uploader) -> Unit, openCollection: (DiscoveryItem) -> Unit,
    search: (String, String) -> Unit, feedback: @Composable () -> Unit,
) {
    val app = app()
    val context = LocalContext.current
    var picker by remember { mutableStateOf(false) }
    if (picker) LibraryPicker(data.video) { picker = false }
    val columns = LayoutColumns.VIDEO.read(app.prefs)
    val grid = rememberLazyStaggeredGridState()
    val playback = remember(data.video.site, data.video.id) { PlaybackPauseHandle() }
    var target by remember(data.video) { mutableStateOf<Video?>(null) }
    val openRelated: (Video) -> Unit = { entry -> playback.pause(); open(entry) }
    DetailInteractions(data, open) { actions, comments, subscriptions, marks, collectionAction ->
        DetailBody(data, grid, back, comments, playback) {
            DetailOverview(grid, data.related, columns, app.prefs.getBoolean("blurThumbnails", false),
                app.prefs.getBoolean("preview", true), openRelated, { target = it }) {
                item(span = StaggeredGridItemSpan.FullLine) {
                    Column {
                        feedback()
                        DetailHeading(data.video) {
                            TranslatedText(data.video.title, Modifier.fillMaxWidth(), video = data.video)
                        }
                    }
                }
                item(span = StaggeredGridItemSpan.FullLine) {
                    Column {
                        DetailLocalActions(data, share = { context.shareVideo(data.video, video.url) }) { picker = true }
                        actions()
                    }
                }
                if (data.artists.isNotEmpty()) item(span = StaggeredGridItemSpan.FullLine) {
                    VideoArtists(data, subscriptions.hanime, openCollection, subscriptions.collection) { kind, name ->
                        data.searchMetadata(kind, name, search)
                    }
                }
                item(span = StaggeredGridItemSpan.FullLine) { VideoDescription(data) }
                if (data.series.isNotEmpty()) item(span = StaggeredGridItemSpan.FullLine) {
                    EpisodeSelector(data, columns, openRelated)
                }
                item(span = StaggeredGridItemSpan.FullLine) {
                    VideoMetadata(data, openCollection, collectionAction, marks) { kind, name ->
                        data.searchMetadata(kind, name, search)
                    }
                }
                if (data.uploader.isNotBlank()) item(span = StaggeredGridItemSpan.FullLine) {
                    Column(Modifier.fillMaxWidth()) {
                        SectionTitle(stringResource(R.string.vdetail_uploader))
                        UploaderCard(data, openUploader)
                    }
                }
            }
        }
    }
    target?.let { entry -> PreviewDialog(app, entry, { target = null }) { target = null; openRelated(entry) } }
}

@Composable
internal fun DetailLocalActions(data: Detail, share: () -> Unit, pickLibrary: () -> Unit) {
    val actions = rememberDeviceActions(data.video)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("detail-device")) {
        ActionGroupTitle()
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LocalTile("favorite", actions.favoriteIcon, actions.favoriteLabel, actions.favorite, action = pickLibrary)
            LocalTile("later", actions.laterIcon, actions.laterLabel, actions.later == true,
                enabled = !actions.busy && (actions.later != null || actions.failed),
                loading = actions.busy, action = actions.toggleLater)
            DownloadButton(data) { download ->
                LocalTile("download", Icons.Default.Download, R.string.downloads_add,
                    enabled = data.streams.any { it.downloadable }, action = download)
            }
            LocalTile("share", Icons.Outlined.Share, R.string.haru_share, action = share)
        }
    }
}

@Composable
internal fun DetailHeading(video: Video, title: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 20.dp)) {
        ProvideTextStyle(MaterialTheme.typography.headlineSmall, content = title)
        VideoStats(video)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailActionRow(content: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
internal fun DetailLoadError(messageId: Int, back: () -> Unit, retry: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(vertical = 48.dp).verticalScroll(rememberScrollState())
            .padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
            Icon(Icons.Outlined.CloudOff, null, Modifier.size(48.dp))
            Text(stringResource(messageId), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Button(onClick = retry) {
                Icon(Icons.Default.Refresh, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.haru_retry))
            }
        }
        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.haru_go_back)) }
    }
}

@Composable
internal fun DetailOverview(
    grid: LazyStaggeredGridState, related: List<Video>, columns: Int, hidden: Boolean, preview: Boolean,
    open: (Video) -> Unit, showPreview: (Video) -> Unit, header: LazyStaggeredGridScope.() -> Unit,
) {
    val compact = columns == 2
    val relatedKeys = remember(related) {
        val occurrences = mutableMapOf<String, Int>()
        related.map { video ->
            val id = video.storageId
            val occurrence = occurrences.getOrElse(id) { 0 }
            occurrences[id] = occurrence + 1
            "related:$id:$occurrence"
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(columns), Modifier.fillMaxSize(), state = grid,
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            header()
            if (related.isNotEmpty()) {
                item(span = StaggeredGridItemSpan.FullLine) {
                    Text(stringResource(R.string.vdetail_related), style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 8.dp))
                }
                items(related.size, key = { relatedKeys[it] }, contentType = { "related-video" }) { index ->
                    val entry = related[index]
                    Box(Modifier.padding(horizontal = if (compact) 2.dp else 16.dp, vertical = if (compact) 3.dp else 2.dp)) {
                        FeedTile(entry, hidden, preview, { open(entry) }, { showPreview(entry) },
                            compact = compact, onVideo = open)
                    }
                }
            }
            item(span = StaggeredGridItemSpan.FullLine) { Spacer(Modifier.height(28.dp)) }
        }
        ScrollToTop(grid.scrollIndicatorState) { grid.animateScrollToItem(0) }
    }
}

internal val ActionPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

@Composable
internal fun SectionTitle(text: String) {
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun LoadingBlock(modifier: Modifier, radius: Int) {
    Spacer(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(radius.dp))
        .testTag("detail-loading-block"))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailLoading(video: Video, back: () -> Unit) {
    val card = remember(video) { PageSnapshots.fillMissing(video) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).background(Color.Black)) {
            VideoCoverImage(card, Modifier.matchParentSize(), cacheOnly = true)
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .38f)))
            if (com.hanestl.flule34.player.delayedPlayerIndicator(true, LocalPlayerStartupTime.current)) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            }
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.haru_go_back), tint = Color.White) }
        }
        DetailTabs(null) {}
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
            if (card.title.isNotBlank()) Text(card.title.trim(), style = MaterialTheme.typography.headlineSmall)
            else LoadingBlock(Modifier.fillMaxWidth().height(24.dp), 6)
            VideoStats(card, loading = true)
            Spacer(Modifier.height(20.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(4) { LoadingBlock(Modifier.size(84.dp, 38.dp), 19) }
            }
            Spacer(Modifier.height(24.dp))
            LoadingBlock(Modifier.size(64.dp, 18.dp), 4)
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(5) { index -> LoadingBlock(Modifier.size(if (index % 2 == 0) 68.dp else 88.dp, 32.dp), 16) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoStats(video: Video, loading: Boolean = false, inQueue: Boolean = false) {
    // Only the Hanime detail page has a separate caption for views and publication date.
    val showMetadata = inQueue || video.site != Site.HANIME
    if (inQueue && video.duration.isBlank() && video.views.isBlank() && video.rating == null &&
        video.publishedLabel.isBlank()) return
    FlowRow(Modifier.padding(top = if (inQueue) 16.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(if (inQueue) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (video.duration.isNotBlank()) StatChip(Icons.Default.Schedule, video.duration)
        if (showMetadata && video.views.isNotBlank()) {
            StatChip(Icons.Outlined.Visibility, stringResource(R.string.vdetail_views, video.views))
        }
        video.rating?.let { rating ->
            val votes = if (loading) "" else video.ratingVotes?.let { count ->
                " · " + pluralStringResource(R.plurals.vdetail_votes, count, count)
            }.orEmpty()
            StatChip(Icons.Outlined.ThumbUpAlt, "$rating%$votes")
        }
        if (showMetadata && video.publishedLabel.isNotBlank()) {
            StatChip(Icons.Outlined.CalendarToday, video.publishedLabel)
        }
        if (loading && video.duration.isBlank() && video.views.isBlank() && video.rating == null) {
            LoadingBlock(Modifier.size(72.dp, 32.dp), 16)
            LoadingBlock(Modifier.size(96.dp, 32.dp), 16)
        }
    }
}

@Composable
private fun StatChip(icon: ImageVector, label: String) {
    Surface(shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun DetailTabs(pager: PagerState?, select: (Int) -> Unit) {
    val selected = pager?.currentPage ?: 0
    val enabled = pager != null
    Box(Modifier.fillMaxWidth().height(36.dp).background(MaterialTheme.colorScheme.surface)) {
        Row(Modifier.matchParentSize()) {
            listOf(R.string.vdetail_intro, R.string.account_comments).forEachIndexed { index, title ->
                val active = selected == index
                Box(Modifier.weight(1f).fillMaxHeight().selectable(active, enabled, Role.Tab) { select(index) },
                    contentAlignment = Alignment.Center) {
                    Text(stringResource(title), style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else .6f))
                }
            }
        }
        if (pager != null) Spacer(Modifier.align(Alignment.BottomStart).layout { measurable, constraints ->
            val line = measurable.measure(constraints)
            val tabWidth = constraints.maxWidth / 2f
            layout(constraints.maxWidth, line.height) {
                val page = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                val x = (tabWidth - line.width) / 2f + tabWidth * page
                line.placeRelative(x.roundToInt(), 0)
            }
        }.width(40.dp).height(3.dp).testTag("detail-tab-indicator")
            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
    }
    HorizontalDivider()
}

@Composable
internal fun ColumnScope.PlayerWithDetails(data: Detail, content: LazyListScope.() -> Unit) {
    val overview = rememberLazyListState()
    DetailBody(data, overview) { TopLazyColumn(state = overview, content = content) }
}

internal val LocalCommentPlayer = staticCompositionLocalOf<PlayerCollapseState?> { null }

@Composable
internal fun DetailBody(
    data: Detail, overview: ScrollableState, back: (() -> Unit)? = null,
    comments: (@Composable (LazyListState) -> Unit)? = null, playback: PlaybackPauseHandle? = null,
    content: @Composable () -> Unit,
) {
    val discussion = rememberLazyListState()
    val pager = rememberPagerState { if (comments == null) 1 else 2 }
    val scope = rememberCoroutineScope()
    val collapse = remember(data.video.site, data.video.id, pager, overview, discussion) {
        PlayerCollapseState {
            val list = if (pager.currentPage == 0) overview else discussion
            !list.canScrollBackward
        }
    }
    val focus = LocalFocusManager.current
    LaunchedEffect(pager.currentPage, collapse) {
        if (pager.currentPage == 0 && collapse.composingComment) focus.clearFocus()
    }
    Column(Modifier.fillMaxSize()) {
        VideoPlayer(data, Modifier.fillMaxWidth(), collapse, onBack = back, pauseHandle = playback)
        val body = Modifier.weight(1f).nestedScroll(collapse)
        if (comments == null) Box(body) { content() }
        else {
            DetailTabs(pager) { scope.launch { pager.animateScrollToPage(it) } }
            var visited by rememberSaveable(data.video.id) { mutableStateOf(false) }
            LaunchedEffect(pager.currentPage) { if (pager.currentPage == 1) visited = true }
            HorizontalPager(state = pager, modifier = body, beyondViewportPageCount = 1) { page ->
                if (page == 0) content()
                else if (visited || pager.currentPage == 1) {
                    CompositionLocalProvider(LocalCommentPlayer provides collapse) { comments(discussion) }
                }
            }
        }
    }
}
