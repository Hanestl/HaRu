package com.hanestl.flule34

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

@Composable
internal fun pagingForeground() = pagingResumed() && LocalWindowInfo.current.isWindowFocused

// A modal dialog owns window focus while the launching composable still owns its read.
@Composable
internal fun pagingResumed(): Boolean {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    return state == Lifecycle.State.RESUMED
}

// Placement, not composition: lazy layouts may compose an off-screen footer ahead of time.
// Restore and short pages work without a scroll gesture, including when prefetch is off.
@Composable
internal fun PageBoundary(cursor: Int, enabled: Boolean = true, next: () -> Unit) {
    val load by rememberUpdatedState(next)
    var visible by remember { mutableStateOf(false) }
    Spacer(Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned {
        visible = !it.boundsInWindow().isEmpty
    })
    if (enabled && visible && pagingForeground()) LaunchedEffect(cursor) {
        // Let a newly appended row move this footer off screen before considering another read.
        delay(180)
        if (visible) load()
    }
}
