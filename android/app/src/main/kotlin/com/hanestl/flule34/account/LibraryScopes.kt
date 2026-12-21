package com.hanestl.flule34.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.*
import com.hanestl.flule34.R
import com.hanestl.flule34.downloads.DownloadsScreen
import com.hanestl.flule34.storage.LocalLibraryScreen
import com.hanestl.flule34.storage.LocalShelf
import com.hanestl.flule34.storage.LocalShelfScreen
import kotlinx.coroutines.launch

@Composable
internal fun LibraryScopes(
    values: Map<String, *>, open: (Video) -> Unit, openDownloadSettings: () -> Unit,
    account: @Composable (Site) -> Unit = { AccountScreen(it, open) },
    shelf: @Composable (LocalShelf, Boolean) -> Unit = { item, active -> LocalShelfScreen(item, open, active = active) },
    downloads: @Composable () -> Unit = { DownloadsScreen(open, openDownloadSettings) },
    library: @Composable (Long?, (Long?) -> Unit) -> Unit = { id, select -> LocalLibraryScreen(open, id, select) },
) {
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    val order = ordered(scopes, values["libraryOrder"] as? String)
    var selected by rememberSaveable { mutableStateOf(order.first()) }
    val holder = rememberSaveableStateHolder()
    val detail = selected == "local" && opened != null
    Column(Modifier.fillMaxSize()) {
        if (!detail) BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 10.dp)) {
            // The segmented button measures its label separately from the leading icon.
            val labelWidth = (maxWidth / order.size - 20.dp - 8.dp - 8.dp).coerceAtLeast(1.dp)
            val localLabel = stringResource(R.string.haru_local_device)
            val measurer = rememberTextMeasurer()
            val rowHeight = with(LocalDensity.current) {
                val bounds = Constraints(maxWidth = labelWidth.roundToPx())
                listOf(localLabel, Site.R34.label, Site.HANIME.label).maxOf { label ->
                    measurer.measure(label, MaterialTheme.typography.labelLarge, constraints = bounds).size.height
                }.toDp() + 8.dp
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                order.forEachIndexed { index, scope ->
                    val site = when (scope) {
                        "rule34video" -> Site.R34
                        "hanime" -> Site.HANIME
                        else -> null
                    }
                    SegmentedButton(
                        modifier = Modifier.heightIn(min = rowHeight),
                        selected = selected == scope, onClick = {
                            if (selected != "local" || opened == null) {
                                opened = null
                                selected = scope
                            }
                        },
                        shape = SegmentedButtonDefaults.itemShape(index, order.size),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        icon = {
                            Box(Modifier.size(20.dp).testTag("scope-icon-$scope")) {
                                if (site == null) Icon(Icons.Outlined.Smartphone, null, Modifier.fillMaxSize())
                                else BrandMark(site, size = 20)
                            }
                        },
                    ) {
                        // The label slot is one line high even when the segment is taller.
                        Text(site?.label ?: localLabel,
                            modifier = Modifier.widthIn(max = labelWidth).wrapContentHeight(unbounded = true),
                            textAlign = TextAlign.Center)
                    }
                }
            }
        }
        Box(Modifier.weight(1f)) {
            holder.SaveableStateProvider(selected) {
                when (selected) {
                    "rule34video" -> account(Site.R34)
                    "hanime" -> account(Site.HANIME)
                    else -> LocalScope(
                        opened = { opened },
                        select = { if (selected == "local") opened = it },
                        shelf = shelf, library = library, downloads = downloads,
                    )
                }
            }
        }
    }
}

private enum class LocalTab(val title: Int) {
    HISTORY(R.string.libscope_history), FAVORITES(R.string.storage_libraries),
    LATER(R.string.local_shelf_later), DOWNLOADS(R.string.libscope_downloads),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryTabs(titles: List<String>, selected: Int, select: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val style = MaterialTheme.typography.labelLarge
        val cell = maxWidth / titles.size
        val scroll = cell < maxOf(48.dp, 36.dp * density.fontScale)
        // A scrollable TabRow computes intrinsic height before applying the individual
        // tab widths. Measure with the real width so multi-line labels are never clipped.
        val width = if (!scroll) cell else with(density) {
            val longest = titles.maxOf { measurer.measure(it, style).size.width }.toDp()
            (longest + 16.dp).coerceIn(64.dp, maxOf(64.dp, maxWidth / 2))
        }
        val height = with(density) {
            val bounds = Constraints(maxWidth = (width.roundToPx() - 2 * 4.dp.roundToPx() - 1).coerceAtLeast(1))
            maxOf(48.dp, titles.maxOf { measurer.measure(it, style, constraints = bounds).size.height }.toDp() + 16.dp)
        }
        val buttons: @Composable () -> Unit = {
            titles.forEachIndexed { index, title ->
                val size = if (scroll) Modifier.width(width) else Modifier
                Tab(selected = index == selected, modifier = size.height(height),
                    selectedContentColor = MaterialTheme.colorScheme.primary,
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = { select(index) }) {
                    Text(title, Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        style = style, textAlign = TextAlign.Center)
                }
            }
        }
        if (scroll) {
            PrimaryScrollableTabRow(selected, edgePadding = 0.dp, minTabWidth = width,
                containerColor = MaterialTheme.colorScheme.background, tabs = buttons)
        } else PrimaryTabRow(selected, containerColor = MaterialTheme.colorScheme.background, tabs = buttons)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalScope(
    opened: () -> Long?, select: (Long?) -> Unit,
    shelf: @Composable (LocalShelf, Boolean) -> Unit,
    library: @Composable (Long?, (Long?) -> Unit) -> Unit, downloads: @Composable () -> Unit,
) {
    val pages = LocalTab.entries
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val source = opened()
    val detail = source != null
    // Cover the gap between a tab click and the first pager animation frame.
    var switching by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        if (!detail) LibraryTabs(pages.map { stringResource(it.title) }, pager.currentPage) { index ->
            if (opened() == null && !switching && index != pager.currentPage) {
                switching = true
                scope.launch {
                    try { pager.scrollToPage(index) }
                    finally { switching = false }
                }
            }
        }
        HorizontalPager(state = pager, userScrollEnabled = !detail, modifier = Modifier.weight(1f)) { index ->
            val active = pager.currentPage == index
            when (pages[index]) {
                LocalTab.HISTORY -> shelf(LocalShelf.BROWSE, active)
                LocalTab.LATER -> shelf(LocalShelf.LATER, active)
                LocalTab.DOWNLOADS -> downloads()
                LocalTab.FAVORITES -> library(source) { next ->
                    val canOpen = !switching && !pager.isScrollInProgress && pager.currentPage == index
                    if (opened() == source && (next == null || canOpen)) select(next)
                }
            }
        }
    }
}
