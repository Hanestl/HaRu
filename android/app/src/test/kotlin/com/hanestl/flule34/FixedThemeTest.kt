package com.hanestl.flule34

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedThemeTest {
    @Test fun flutterSeedAndCustomSurfacesStayPaired() {
        val light = haruFixedColorScheme(false)
        val dark = haruFixedColorScheme(true)
        assertEquals(Color(0xFF33618D), light.primary)
        assertEquals(Color(0xFF9ECAFC), dark.primary)
        assertEquals(Color(0xFFD6E4F7), light.secondaryContainer)
        assertEquals(Color(0xFF3B4857), dark.secondaryContainer)
        assertEquals(Color(0xFFF1F2F4), light.surfaceContainerLow)
        assertEquals(Color(0xFF242529), dark.surfaceContainerLow)
        assertEquals(Color(0xFFF7F7F8), light.background)
        assertEquals(Color(0xFF1B1C1F), dark.background)
    }

    @Test fun textRemainsReadableOnCardsButtonsAndNavigation() {
        fun readable(text: Color, surface: Color) {
            val a = text.luminance()
            val b = surface.luminance()
            val contrast = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
            assertTrue("$text on $surface: $contrast", contrast >= 4.5f)
        }
        for (dark in listOf(false, true)) {
            val colors = haruFixedColorScheme(dark)
            readable(colors.onBackground, colors.background)
            readable(colors.onSurface, colors.surfaceContainerLow)
            readable(colors.onSurfaceVariant, colors.surfaceContainerLow)
            readable(colors.onPrimary, colors.primary)
            readable(colors.onSecondaryContainer, colors.secondaryContainer)
            readable(colors.error, colors.surfaceContainerLow)
        }
    }
}
