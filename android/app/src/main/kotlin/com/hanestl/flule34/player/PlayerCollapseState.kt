package com.hanestl.flule34.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

internal class PlayerCollapseState(private val threshold: Float) : NestedScrollConnection {
    var collapsed by mutableStateOf(false)
        private set
    var composingComment by mutableStateOf(false)
    private var allowed = false
    private var distance = 0f

    fun allow(value: Boolean) {
        allowed = value
        if (!value) expand()
    }

    fun expand() {
        distance = 0f
        collapsed = false
    }

    fun onListAtTop() {
        if (!composingComment) expand()
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && allowed && !composingComment) {
            // Observe only real drags. Animating the viewport must not trigger another collapse.
            if (available.y > 0f) expand()
            else if (collapsed) {
                distance = (distance - consumed.y).coerceIn(0f, threshold)
                if (distance <= 0f) expand()
            } else {
                distance = (distance - consumed.y).coerceIn(0f, threshold)
                if (distance >= threshold) collapsed = true
            }
        }
        return Offset.Zero
    }
}
