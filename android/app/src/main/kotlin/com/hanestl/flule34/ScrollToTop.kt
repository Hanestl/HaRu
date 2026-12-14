package com.hanestl.flule34

import androidx.compose.foundation.ScrollIndicatorState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Icon
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
