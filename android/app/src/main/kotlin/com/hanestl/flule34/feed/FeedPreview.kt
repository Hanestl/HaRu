@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.hanestl.flule34.feed

import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.hanestl.flule34.account.Actions
import com.hanestl.flule34.account.AccountApi
import com.hanestl.flule34.account.CollectionPicker
import com.hanestl.flule34.account.LoginDialog
import com.hanestl.flule34.account.Shelf
import com.hanestl.flule34.account.Status
import com.hanestl.flule34.account.accountApi
import com.hanestl.flule34.account.rememberTasks
import com.hanestl.flule34.downloads.DownloadButton
import com.hanestl.flule34.storage.LibraryPicker
import java.util.Locale
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.ThumbUpAlt
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.network.SiteApi
import com.hanestl.flule34.network.mediaHeaders
import com.hanestl.flule34.translate.TranslatedContent
import kotlinx.coroutines.*

// Do not turn a blocked long press into a tap when the finger is lifted.
private fun Modifier.ignoreLongPress() = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (awaitLongPressOrCancellation(down.id) != null) {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

private val thumbnailTail = Regex("/[0-9]+x[0-9]+/[0-9]+[.][^/]+$")

internal fun cardThumbnail(site: Site, original: String): String {
    if (site != Site.R34) return original
    val uri = try { java.net.URI(original) } catch (_: java.net.URISyntaxException) { return original }
    if (uri.host == null || !(uri.scheme.equals("https", true) || uri.scheme.equals("http", true))) return original
    val path = uri.rawPath ?: return original
    val match = thumbnailTail.find(path) ?: return original
    // Replace only the path suffix. Signed query parameters must remain byte-for-byte intact.
    val end = original.substringBefore('#').substringBefore('?').length
    return original.replaceRange(end - match.value.length, end, "/preview.jpg")
}

@Composable
private fun CardThumbnail(site: Site, original: String, hidden: Boolean) {
    val preferred = remember(site, original) { cardThumbnail(site, original) }
    var source by remember(site, original) { mutableStateOf<String?>(preferred) }
    val request = source
    if (request == null) {
        Icon(Icons.Outlined.BrokenImage, null, Modifier.size(42.dp).testTag("feed-cover-broken"), tint = Color.White)
        return
    }
    key(request) {
        var loading by remember { mutableStateOf(true) }
        AsyncImage(request, null, Modifier.fillMaxSize().then(if (hidden) Modifier.blur(18.dp) else Modifier),
            contentScale = ContentScale.Crop,
            onSuccess = { loading = false },
            onError = { source = original.takeUnless { it == request } })
        if (loading) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xff2b2c34), Color(0xff202126)))),
                contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
internal fun FeedTile(
    video: Video, hidden: Boolean, preview: Boolean, open: () -> Unit, showPreview: () -> Unit,
    compact: Boolean = false, onVideo: (Video) -> Unit = { open() },
    removeFromLibrary: (() -> Unit)? = null,
    removeLabel: Int = R.string.storage_remove_from,
    onPlaylistRemoved: (String) -> Unit = {},
) {
    var actions by remember(video) { mutableStateOf(false) }
    val canPreview = preview && !hidden
    val config = LocalViewConfiguration.current
    val previewConfig = remember(config) {
        object : ViewConfiguration by config {
            override val longPressTimeoutMillis = 1_000L
        }
    }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xff25252d)),
            contentAlignment = Alignment.Center) {
            if (video.thumbnail.isBlank()) {
                Icon(Icons.Outlined.Movie, null, Modifier.size(42.dp), tint = Color.White)
            } else if (!hidden || Build.VERSION.SDK_INT >= 31) {
                CardThumbnail(video.site, video.thumbnail, hidden)
            }
            if (hidden) Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.feed_hidden),
                Modifier.align(Alignment.TopStart).padding(8.dp).background(Color.Black.copy(alpha = .87f), CircleShape)
                    .padding(6.dp).size(16.dp), tint = Color.White)
            CompositionLocalProvider(LocalViewConfiguration provides previewConfig) {
                Box(Modifier.matchParentSize().testTag("feed-cover")
                    .then(if (hidden) Modifier.ignoreLongPress() else Modifier).combinedClickable(
                    onClick = open, onLongClickLabel = stringResource(R.string.feed_home_preview),
                    onLongClick = if (canPreview) showPreview else null))
            }
            FilledTonalIconButton(onClick = { actions = true },
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(36.dp).ignoreLongPress()) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.feed_home_actions))
            }
            if (video.duration.isNotBlank()) {
                Text(video.duration, Modifier.align(Alignment.BottomStart).padding(8.dp)
                    .background(Color.Black.copy(alpha = .87f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1)
            }
        }
        TranslatedContent(video.title, video.site, "title", video) { title, edit ->
            val inset = if (compact) 7.dp else 9.dp
            Column(Modifier.fillMaxWidth().combinedClickable(
                onClick = open, onLongClickLabel = stringResource(R.string.translate_edit), onLongClick = edit,
            ).padding(start = inset, end = inset, top = if (compact) 6.dp else 7.dp, bottom = inset)) {
                Text(title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                val posted = video.publishedLabel
                val rating = video.rating?.let { percent ->
                    "$percent%" + (video.ratingVotes?.let { " (${compactCount(it.toString())})" } ?: "")
                }.orEmpty()
                if (compact) {
                    if (posted.isNotBlank()) Meta(posted, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(4.dp))
                }
                Row(Modifier.fillMaxWidth()) {
                    if (!compact) Meta(posted, Modifier.weight(1f))
                    Meta(rating, Modifier.weight(1f), Icons.Outlined.ThumbUpAlt, if (compact) Arrangement.Start else Arrangement.Center)
                    Meta(compactCount(video.views), Modifier.weight(1f), Icons.Outlined.Visibility, Arrangement.End)
                }
            }
        }
    }
    if (actions) VideoActions(video, onVideo, removeFromLibrary = removeFromLibrary, removeLabel = removeLabel,
        onPlaylistRemoved = onPlaylistRemoved) { actions = false }
}

internal fun compactCount(raw: String): String {
    val value = raw.replace(",", "").trim().toLongOrNull() ?: return raw
    if (value < 1000) return raw
    val unit = if (value >= 1_000_000) 1_000_000 else 1_000
    val format = if (value >= unit * 10 || value % unit == 0L) "%.0f" else "%.1f"
    return String.format(Locale.ROOT, format, value.toDouble() / unit) + if (unit == 1000) "K" else "M"
}

@Composable
private fun Meta(text: String, modifier: Modifier, icon: ImageVector? = null, align: Arrangement.Horizontal = Arrangement.Start) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier, horizontalArrangement = align, verticalAlignment = Alignment.CenterVertically) {
        if (text.isNotBlank()) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(14.dp), tint = tint)
                Spacer(Modifier.width(3.dp))
            }
            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, color = tint, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun MenuAction(label: Int, icon: ImageVector, enabled: Boolean = true, click: () -> Unit) {
    ListItem(headlineContent = { Text(stringResource(label)) },
        leadingContent = { Icon(icon, null) },
        modifier = Modifier.clickable(enabled = enabled, onClick = click))
}

@Composable
internal fun CardAccountRows(
    site: Site, state: Actions?, removeLabel: Int, busy: Boolean, loading: Boolean, retryRead: Boolean,
    retry: () -> Unit, like: () -> Unit, favorite: () -> Unit,
) {
    @Composable fun row(label: Int, icon: ImageVector, reading: Int, failed: Int, action: () -> Unit) {
        if (loading) {
            ListItem(headlineContent = { Text(stringResource(reading)) },
                leadingContent = { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) })
        } else if (retryRead) {
            MenuAction(failed, icon, !busy, retry)
        } else {
            MenuAction(label, icon, !busy, action)
        }
    }
    val active = state?.favorite == true
    if (site == Site.HANIME) {
        val liked = state?.liked == true
        if (removeLabel != R.string.card_unlike) row(if (liked) R.string.card_unlike else R.string.libscope_likes,
            if (liked) Icons.Default.ThumbUp else Icons.Outlined.ThumbUp,
            R.string.card_like_loading, R.string.card_like_retry, like)
        if (removeLabel != R.string.card_unsave) row(if (active) R.string.card_unsave else R.string.account_saved,
            if (active) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
            R.string.card_saved_loading, R.string.card_saved_retry, favorite)
    } else if (removeLabel != R.string.card_unfavorite) {
        row(if (active) R.string.card_unfavorite else R.string.account_favorites,
            if (active) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            R.string.card_favorite_loading, R.string.card_favorite_retry, favorite)
    }
}

private enum class CardPanel { MENU, LOGIN, LIBRARY, PLAYLIST }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoActions(
    video: Video, onVideo: (Video) -> Unit,
    loadDetail: suspend (HaruApp, Video) -> Detail = { app, item -> app.api.detail(item) },
    signedIn: Boolean = !app().prefs.getString("account_${video.site.name}_id", null).isNullOrBlank(),
    fetch: suspend AccountApi.(Video) -> Actions = AccountApi::actions,
    favorite: suspend AccountApi.(Video, Boolean) -> Unit = { item, enabled -> membership(item, enabled) },
    removeFromLibrary: (() -> Unit)? = null,
    removeLabel: Int = R.string.storage_remove_from,
    onPlaylistRemoved: (String) -> Unit = {},
    close: () -> Unit,
) = key(video.site, video.id) {
    val context = LocalContext.current
    val app = context.applicationContext as HaruApp
    val api = accountApi(video.site)
    val hanime = video.site == Site.HANIME
    var panel by remember { mutableStateOf(CardPanel.MENU) }
    var state by remember { mutableStateOf<Actions?>(null) }
    val tasks = rememberTasks()
    val refresh = { tasks.launchRead { state = api.fetch(video) } }
    LaunchedEffect(signedIn) { if (signedIn) refresh() else state = null }
    fun accountAction(change: suspend (Actions) -> Unit) {
        val current = state
        when {
            !signedIn -> panel = CardPanel.LOGIN
            current == null -> refresh()
            else -> tasks.launchTask { change(current); close() }
        }
    }
    var detail by remember { mutableStateOf<Detail?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failed = false
        try { detail = loadDetail(app, video) } catch (e: Exception) { ensureActive(); failed = true }
    }
    when (panel) {
        CardPanel.LOGIN -> LoginDialog(video.site, close, close)
        CardPanel.LIBRARY -> LibraryPicker(video, onDismiss = close)
        CardPanel.PLAYLIST -> CollectionPicker(api, video, Shelf.PLAYLISTS, state ?: Actions(),
            onVideo, onPlaylistRemoved = onPlaylistRemoved, close = close)
        CardPanel.MENU -> ModalBottomSheet(onDismissRequest = { if (!tasks.writing) close() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = {
                it != SheetValue.Hidden || !tasks.writing
            })) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                val needsState = signedIn && state == null
                val retryRead = needsState && tasks.error == R.string.account_failure
                val showInline = hanime || removeLabel != R.string.card_unfavorite
                CardAccountRows(video.site, state, removeLabel, tasks.busy,
                    loading = needsState && tasks.error == 0, retryRead = retryRead, retry = refresh,
                    like = { accountAction { api.rate(video, true, !it.liked) } },
                    favorite = { accountAction { api.favorite(video, !it.favorite) } })
                if (!showInline || !needsState || (!retryRead && tasks.error != 0)) tasks.Status(video.site, refresh)
                val loaded = detail
                if (loaded != null) {
                    DownloadButton(loaded) { download ->
                        MenuAction(R.string.downloads_add, Icons.Outlined.Download, click = download)
                    }
                } else {
                    MenuAction(if (failed) R.string.downloads_retry else R.string.downloads_add,
                        if (failed) Icons.Default.Refresh else Icons.Outlined.Download, failed) { attempt++ }
                }
                MenuAction(R.string.vdetail_local, Icons.Outlined.LibraryAdd, !tasks.writing) {
                    if (!tasks.writing) panel = CardPanel.LIBRARY
                }
                if (!hanime) MenuAction(R.string.account_lists, Icons.AutoMirrored.Filled.PlaylistAdd, !tasks.busy) {
                    when {
                        !signedIn -> panel = CardPanel.LOGIN
                        state == null -> refresh()
                        else -> panel = CardPanel.PLAYLIST
                    }
                }
                MenuAction(R.string.haru_share, Icons.Outlined.Share, !tasks.writing) {
                    if (tasks.writing) return@MenuAction
                    close()
                    context.shareVideo(video)
                }
                if (removeFromLibrary != null) {
                    HorizontalDivider()
                    MenuAction(removeLabel, Icons.Default.RemoveCircleOutline, !tasks.busy) {
                        close()
                        removeFromLibrary()
                    }
                }
            }
        }
    }
}

internal suspend fun resolvePreview(api: SiteApi, video: Video, stale: String): String? {
    if (video.preview.isNotBlank() && video.preview != stale) return video.preview
    if (video.site == Site.HANIME) {
        // Hanime cards usually have no clip. Use the watch page by ID, never a title search.
        val detail = if (stale.isEmpty()) api.detail(video) else api.refreshDetail(video)
        val candidates = detail.streams.filterNot { it.url == stale }.ifEmpty { detail.streams }
        return candidates.minByOrNull { it.quality.substringBefore('p').toIntOrNull() ?: Int.MAX_VALUE }?.url
    }
    for (query in previewQueries(video)) {
        currentCoroutineContext().ensureActive()
        val results = runCatching { api.feed(video.site, query) }.getOrDefault(emptyList())
        val match = results.firstOrNull { it.id == video.id && it.preview.isNotBlank() && it.preview != stale }
        if (match != null) return match.preview
    }
    return null
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun PreviewDialog(
    app: HaruApp, video: Video, dismiss: () -> Unit,
    resolve: suspend (String) -> String? = { stale -> resolvePreview(app.api, video, stale) },
    open: () -> Unit,
) {
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { dismiss() }
    var attempt by remember(video) { mutableIntStateOf(0) }
    var stale by remember(video, attempt) { mutableStateOf("") }
    var url by remember(video, attempt, stale) { mutableStateOf<String?>(null) }
    var failed by remember(video, attempt) { mutableStateOf(false) }
    var ready by remember(video, attempt, stale) { mutableStateOf(false) }
    LaunchedEffect(video, attempt, stale) {
        url = try {
            withTimeoutOrNull(15000) { resolve(stale) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        failed = url == null
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.matchParentSize().testTag("preview-scrim").clickable(
                interactionSource = null, indication = null, onClickLabel = stringResource(R.string.feed_close), onClick = dismiss))
            Surface(Modifier.safeDrawingPadding().padding(12.dp).widthIn(max = 560.dp).fillMaxWidth()
                .aspectRatio(16f / 9f).testTag("preview-panel"),
                shape = RoundedCornerShape(18.dp), color = Color.Black, shadowElevation = 10.dp) {
                Box(contentAlignment = Alignment.Center) {
                    if (video.thumbnail.isNotBlank() && !ready) {
                        AsyncImage(video.thumbnail, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                    val source = url
                    if (!failed && source != null) {
                        PreviewPlayer(app, video, source, { ready = true }) {
                            if (stale.isEmpty()) stale = source else failed = true
                        }
                    }
                    Box(Modifier.matchParentSize().clickable(onClick = open))
                    if (failed) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.PlayDisabled, null, Modifier.size(34.dp), tint = Color.White.copy(alpha = .7f))
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.feed_unavailable), color = Color.White)
                            Spacer(Modifier.height(4.dp))
                            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.feed_retry), color = Color.White) }
                        }
                    } else if (!ready) CircularProgressIndicator(Modifier.size(30.dp), color = Color.White)
                }
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun PreviewPlayer(app: HaruApp, video: Video, source: String, ready: () -> Unit, failed: () -> Unit) {
    val player = remember(video.site, source) {
        val data = OkHttpDataSource.Factory(app.client).setDefaultRequestProperties(mediaHeaders(video.site))
        ExoPlayer.Builder(app).setMediaSourceFactory(DefaultMediaSourceFactory(data)).build().apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaItem(MediaItem.fromUri(source))
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { ready() }
            override fun onPlayerError(error: PlaybackException) { failed() }
        }
        player.addListener(listener)
        player.prepare()
        onDispose { player.removeListener(listener); player.release() }
    }
    LifecycleResumeEffect(player) {
        player.play()
        onPauseOrDispose { player.pause() }
    }
    AndroidView(factory = { context -> PlayerView(context).apply { useController = false } },
        modifier = Modifier.fillMaxSize(), update = { it.player = player })
}
