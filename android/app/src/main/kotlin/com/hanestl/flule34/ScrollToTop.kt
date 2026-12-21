package com.hanestl.flule34

import androidx.compose.foundation.ScrollIndicatorState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hanestl.flule34.storage.storageId
import kotlinx.coroutines.launch

@Composable
internal fun BoxScope.ScrollToTop(indicator: ScrollIndicatorState?, scroll: suspend () -> Unit) {
    if (indicator == null) return
    val show by remember(indicator) {
        derivedStateOf {
            val height = indicator.viewportSize
            val offset = indicator.scrollOffset
            height > 0 && offset > height && offset != Int.MAX_VALUE
        }
    }
    val scope = rememberCoroutineScope()
    if (show && WindowInsets.ime.getBottom(LocalDensity.current) == 0) {
        SmallFloatingActionButton(
            onClick = { scope.launch { scroll() } },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 56.dp),
        ) { Icon(Icons.Default.ArrowUpward, stringResource(R.string.feed_top)) }
    }
}

@Composable
internal fun TopLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: LazyListScope.() -> Unit,
) {
    Box(modifier) {
        LazyColumn(Modifier.fillMaxSize(), state, contentPadding, content = content)
        ScrollToTop(state.scrollIndicatorState) { state.animateScrollToItem(0) }
    }
}

@Composable
internal fun TopLazyGrid(
    columns: GridCells,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    state: LazyGridState = rememberLazyGridState(),
    content: LazyGridScope.() -> Unit,
) {
    Box(modifier) {
        LazyVerticalGrid(columns, Modifier.fillMaxSize(), state, contentPadding, content = content)
        ScrollToTop(state.scrollIndicatorState) { state.animateScrollToItem(0) }
    }
}

// Stable cross-site keys anchor both browsing and selection. Keep the footer below both lanes.
@Composable
internal fun VideoMasonry(
    videos: List<Video>, columns: Int, modifier: Modifier = Modifier,
    state: LazyStaggeredGridState = rememberLazyStaggeredGridState(),
    bottom: Dp = 20.dp, footer: (@Composable () -> Unit)? = null,
    card: @Composable (Video, Boolean) -> Unit,
) {
    val count = columns.coerceIn(1, 2)
    val gap = if (count == 2) 6.dp else 12.dp
    Box(modifier.fillMaxSize()) {
        LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(count), Modifier.fillMaxSize(), state = state,
            contentPadding = PaddingValues(start = gap, top = gap, end = gap, bottom = bottom),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalItemSpacing = gap) {
            items(videos, key = { it.storageId }) { video -> card(video, count == 2) }
            if (footer != null) item(span = StaggeredGridItemSpan.FullLine) {
                Column(Modifier.fillMaxWidth()) { footer() }
            }
        }
        ScrollToTop(state.scrollIndicatorState) { state.animateScrollToItem(0) }
    }
}
