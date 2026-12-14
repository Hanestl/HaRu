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
import kotlinx.coroutines.launch

@Composable
internal fun LibraryScopes(
    values: Map<String, *>, open: (Video) -> Unit, openDownloadSettings: () -> Unit,
    account: @Composable (Site) -> Unit = { AccountScreen(it, open) },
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
                        library = library, downloads = downloads,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalScope(
    opened: () -> Long?, select: (Long?) -> Unit,
    library: @Composable (Long?, (Long?) -> Unit) -> Unit, downloads: @Composable () -> Unit,
) {
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    val source = opened()
    val detail = source != null
    // Cover the gap between a tab click and the first pager animation frame.
    var switching by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        if (!detail) PrimaryTabRow(pager.currentPage, containerColor = MaterialTheme.colorScheme.background) {
            listOf(R.string.storage_libraries, R.string.libscope_downloads).forEachIndexed { index, label ->
                Tab(selected = pager.currentPage == index,
                    selectedContentColor = MaterialTheme.colorScheme.primary,
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = {
                        if (opened() == null && !switching && index != pager.currentPage) {
                            switching = true
                            scope.launch {
                                try { pager.animateScrollToPage(index) }
                                finally { switching = false }
                            }
                        }
                    },
                    text = { Text(stringResource(label)) })
            }
        }
        HorizontalPager(state = pager, userScrollEnabled = !detail, modifier = Modifier.weight(1f)) { index ->
            if (index == 0) {
                library(source) { next ->
                    val canOpen = !switching && !pager.isScrollInProgress && pager.currentPage == 0
                    if (opened() == source && (next == null || canOpen)) select(next)
                }
            } else downloads()
        }
    }
}
