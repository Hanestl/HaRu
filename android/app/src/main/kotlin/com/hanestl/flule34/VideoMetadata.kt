package com.hanestl.flule34

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.staggeredgrid.*
import com.hanestl.flule34.feed.FeedTile
import com.hanestl.flule34.feed.PreviewDialog
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import coil3.compose.SubcomposeAsyncImage
import com.hanestl.flule34.account.*
import com.hanestl.flule34.network.DiscoveryItem
import com.hanestl.flule34.translate.TranslatedText

@Composable
internal fun VideoDescription(data: Detail) {
    val video = data.video
    val hanime = video.site == Site.HANIME
    val title = if (hanime) data.descriptionTitle.trim() else ""
    val uploader = data.uploader.trim().takeIf { name ->
        hanime && name.isNotEmpty() && data.artists.none { it.trim().equals(name, ignoreCase = true) }
    }
    val metadata = if (hanime) listOfNotNull(
        video.views.trim().takeIf { it.isNotEmpty() }?.let { count ->
            val label = count.toLongOrNull()?.let { String.format(java.util.Locale.US, "%,d", it) } ?: count
            stringResource(R.string.vdetail_views, label)
        },
        video.publishedLabel.takeIf { it.isNotBlank() },
    ).joinToString(" · ") else ""
    if (data.description.isBlank() && metadata.isBlank() && title.isBlank()) return
    val card = if (hanime) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(8.dp))
        .padding(horizontal = 12.dp, vertical = 10.dp) else Modifier
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp).then(card)) {
        var expanded by rememberSaveable(video.site, video.id, data.description) { mutableStateOf(false) }
        val lineLimit = 3
        var collapsible by remember(video.site, video.id, data.description) { mutableStateOf(false) }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (uploader != null) Text(stringResource(R.string.vdetail_uploader_name, uploader),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (metadata.isNotBlank()) Text(metadata, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.titleSmall)
                if (data.description.isNotBlank()) Text(data.description, style = MaterialTheme.typography.bodyMedium,
                    color = if (hanime) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else lineLimit,
                    overflow = if (expanded) TextOverflow.Visible else TextOverflow.Ellipsis,
                    onTextLayout = { layout ->
                        // Re-evaluate after a width change even while the whole description is visible.
                        collapsible = layout.lineCount > lineLimit || layout.multiParagraph.didExceedMaxLines
                    })
            }
        }
        if (collapsible) {
            Spacer(Modifier.height(2.dp))
            TextButton({ expanded = !expanded }, modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 30.dp),
                contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(if (expanded) R.string.vdetail_collapse else R.string.vdetail_expand))
            }
        }
    }
}

@Composable
internal fun VideoArtists(
    data: Detail, subscription: ArtistSubscription? = null,
    openCollection: (DiscoveryItem) -> Unit = {},
    collectionSubscription: (DiscoveryItem) -> ArtistSubscription? = { null },
    search: (String, String) -> Unit,
) {
    val names = remember(data.artists) { data.artists.map(String::trim).filter(String::isNotEmpty).distinct() }
    if (names.isEmpty()) return
    val video = data.video
    val limit = if (video.site == Site.R34) 3 else names.size
    var expanded by rememberSaveable(video.site, video.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("detail-artists")) {
        SectionTitle(stringResource(R.string.feed_model))
        (if (expanded) names else names.take(limit)).forEach { name ->
            val item = if (video.site == Site.R34) data.collections.singleOrNull {
                it.kind == "model" && it.title.trim() == name
            } else null
            val action = if (video.site == Site.HANIME) subscription else item?.let(collectionSubscription)
            key(video.site, video.id, name, item?.path) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 52.dp).clickable {
                        if (item != null) openCollection(item) else search("model", name)
                    }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        val avatar = item?.thumbnail.orEmpty().trim()
                        if (avatar.isEmpty()) Icon(Icons.Outlined.Brush, null, Modifier.size(36.dp).padding(6.dp))
                        else SubcomposeAsyncImage(model = avatar, contentDescription = null,
                            modifier = Modifier.size(36.dp).clip(androidx.compose.foundation.shape.CircleShape)
                                .testTag("metadata-avatar-model"), contentScale = ContentScale.Crop,
                            loading = { Icon(Icons.Outlined.Brush, null) },
                            error = { Icon(Icons.Outlined.Brush, null) })
                        Spacer(Modifier.width(10.dp))
                        Text(name + item.voteSuffix(), Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Icon(Icons.Default.ChevronRight, null, Modifier.size(20.dp))
                    }
                    if (action != null) DetailSubscriptionButton(name, action)
                }
            }
        }
        if (names.size > limit) TextButton({ expanded = !expanded },
            modifier = Modifier.padding(horizontal = 16.dp).testTag("detail-artists-expand")) {
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            val remaining = names.size - limit
            Text(if (expanded) stringResource(R.string.vdetail_collapse)
                else pluralStringResource(R.plurals.vdetail_more, remaining, remaining))
        }
    }
}

private fun DiscoveryItem?.voteSuffix() = if (this == null || (upScore == 0 && downScore == 0)) ""
    else " · ↑$upScore ↓$downScore"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoMetadata(
    data: Detail,
    openCollection: (DiscoveryItem) -> Unit = { },
    collectionAction: @Composable (DiscoveryItem, () -> Unit) -> Unit = { _, _ -> },
    marks: CollectionMarks? = null,
    search: (String, String) -> Unit,
) {
    var collection by remember(data.video.site, data.video.id) { mutableStateOf<DiscoveryItem?>(null) }
    fun choose(kind: String, name: String) {
        val item = data.collections.singleOrNull { it.kind == kind && it.title == name }
        when {
            data.video.site == Site.R34 && item != null -> collection = item
            else -> search(kind, name)
        }
    }
    // A staggered-grid item places siblings at the same origin. Give the groups one layout root.
    Column(Modifier.fillMaxWidth()) {
        MetadataGroup(data, data.categories, R.string.feed_category, Icons.Outlined.Category, "category", marks, ::choose)
        MetadataGroup(data, data.tags, R.string.feed_tag, Icons.Default.Tag, "tag", marks, ::choose)
    }
    collection?.let { item ->
        val kindLabel = when (item.kind) {
            "category" -> R.string.feed_category
            else -> R.string.feed_tag
        }
        ModalBottomSheet(onDismissRequest = { collection = null }) {
            ListItem(headlineContent = { Text(stringResource(R.string.vdetail_open_collection, stringResource(kindLabel))) },
                leadingContent = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null) },
                modifier = Modifier.clickable { collection = null; openCollection(item) })
            collectionAction(item) { collection = null }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetadataGroup(data: Detail, values: List<String>, title: Int, icon: ImageVector,
                          kind: String, marks: CollectionMarks?, search: (String, String) -> Unit) {
    val video = data.video
    val tags = remember(values) { values.map { it.trim() }.filter(String::isNotEmpty).distinct() }
    if (tags.isEmpty()) return
    var expanded by rememberSaveable(video.site, video.id, kind) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val (background, outline) = when (kind) {
        "category" -> colors.secondaryContainer.copy(alpha = .35f) to colors.secondary.copy(alpha = .4f)
        else -> colors.surfaceContainerHighest to colors.outlineVariant
    }
    SectionTitle(stringResource(title))
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (if (expanded) tags else tags.take(5)).forEach { tag ->
            val item = data.collections.singleOrNull { it.kind == kind && it.title == tag }
            val suffix = item.voteSuffix()
            val count = if (kind == "tag") data.tagCounts[tag] else null
            val busy = item != null && marks?.updating == item.path
            val followed = item != null && marks?.subscribed(item.path) == true
            Surface(onClick = { search(kind, tag) }, enabled = !busy, modifier = Modifier.widthIn(max = 560.dp),
                shape = RoundedCornerShape(16.dp), color = background, contentColor = colors.onSurface,
                border = BorderStroke(1.dp, outline)) {
                Row(Modifier.wrapContentHeight().padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else {
                            val thumbnail = item?.thumbnail.orEmpty().trim()
                            val size = if (followed) 20.dp else 18.dp
                            if (thumbnail.isEmpty()) Icon(icon, null, Modifier.size(size))
                            else SubcomposeAsyncImage(model = thumbnail, contentDescription = null,
                                modifier = Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape)
                                    .testTag("metadata-avatar-$kind"),
                                contentScale = ContentScale.Crop,
                                loading = { Icon(icon, null, Modifier.fillMaxSize()) },
                                error = { Icon(icon, null, Modifier.fillMaxSize()) })
                            if (followed) Icon(Icons.Default.Notifications, stringResource(R.string.uploader_subscribed),
                                Modifier.align(Alignment.BottomEnd).offset(1.dp, 1.dp).size(12.dp)
                                    .background(colors.primary, androidx.compose.foundation.shape.CircleShape).padding(2.dp),
                                tint = colors.onPrimary)
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                        TranslatedText(tag, Modifier.weight(1f, fill = false), site = video.site, kind = kind, suffix = suffix)
                    }
                    if (count != null && count > 0) {
                        Spacer(Modifier.width(2.dp))
                        Text("（$count）", style = MaterialTheme.typography.labelSmall, color = colors.outline)
                    }
                }
            }
        }
        if (tags.size > 5) OutlinedButton({ expanded = !expanded }, contentPadding = ActionPadding) {
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, Modifier.size(16.dp))
            val remaining = tags.size - 5
            Text(if (expanded) stringResource(R.string.vdetail_collapse)
                else pluralStringResource(R.plurals.vdetail_more, remaining, remaining))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodeSelector(data: Detail, columns: Int = LayoutColumns.VIDEO.read(app().prefs), open: (Video) -> Unit) {
    if (data.series.isEmpty()) return
    val current = data.series.indexOfFirst { it.id == data.video.id }
    val seriesTitle = data.seriesTitle.ifBlank { stringResource(R.string.vdetail_unnamed) }
    var expanded by rememberSaveable(data.video.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        SectionTitle(stringResource(R.string.vdetail_series))
        Text(seriesTitle, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(pluralStringResource(R.plurals.vdetail_count, data.series.size, data.series.size), Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium)
            OutlinedButton({ expanded = true }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 5.dp)) {
                Text(stringResource(R.string.vdetail_expand))
            }
        }
    }
    if (expanded) {
        val app = app()
        val compact = columns == 2
        val hidden = app.prefs.getBoolean("blurThumbnails", false)
        val preview = app.prefs.getBoolean("preview", true)
        var target by remember { mutableStateOf<Video?>(null) }
        val select: (Video) -> Unit = { entry ->
            expanded = false
            if (entry.id != data.video.id) open(entry)
        }
        ModalBottomSheet(onDismissRequest = { expanded = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            // The full-width title occupies index zero. Position the measured card only once.
            val index = current + 1
            val grid = rememberLazyStaggeredGridState(initialFirstVisibleItemIndex = if (current > 0) index else 0)
            LaunchedEffect(grid, index, columns) {
                if (current < 0) return@LaunchedEffect
                repeat(8) {
                    withFrameNanos { }
                    if (grid.isScrollInProgress) return@LaunchedEffect
                    val layout = grid.layoutInfo
                    val card = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return@repeat
                    val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
                    grid.scrollBy(card.offset.y + card.size.height / 2f - center)
                    return@LaunchedEffect
                }
            }
            LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(columns),
                Modifier.fillMaxWidth().fillMaxHeight(.63f).testTag("episode-grid"), state = grid,
                contentPadding = PaddingValues(horizontal = if (compact) 16.dp else 12.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalItemSpacing = if (compact) 2.dp else 0.dp) {
                item(span = StaggeredGridItemSpan.FullLine) {
                    Text(seriesTitle, Modifier.padding(horizontal = if (compact) 4.dp else 8.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleMedium)
                }
                items(data.series.size, key = { data.series[it].id }) { i ->
                    val entry = data.series[i]
                    val active = current == i
                    Box(Modifier.fillMaxWidth().testTag("episode-${entry.id}").semantics { selected = active }) {
                        Box(Modifier.padding(horizontal = if (compact) 2.dp else 6.dp, vertical = if (compact) 2.dp else 3.dp)) {
                            FeedTile(entry, hidden, preview, { select(entry) }, { target = entry },
                                compact = compact, onVideo = select)
                        }
                        if (active) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .6f)),
                            contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.haru_current_episode), color = Color.White,
                                style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                if (!compact) item(span = StaggeredGridItemSpan.FullLine) { Spacer(Modifier.height(16.dp)) }
            }
        }
        target?.let { entry -> PreviewDialog(app, entry, { target = null }) { target = null; select(entry) } }
    }
}
