package com.hanestl.flule34

import androidx.compose.runtime.staticCompositionLocalOf

// Supplied only inside a local list that can build a complete filtered playback queue.
internal val LocalPlayFrom = staticCompositionLocalOf<((Video) -> Unit)?> { null }
