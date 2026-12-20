package com.swaralab.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class SwaraPaletteContrastTest {
    private fun contrastRatio(a: Color, b: Color): Float {
        val l1 = a.luminance()
        val l2 = b.luminance()
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    @Test
    fun allPalettesProvideReadableInkOnPaperAndCards() {
        for (themeId in SwaraThemeId.entries) {
            val palette = SwaraPalette.preview(themeId)
            val inkOnPaper = contrastRatio(palette.ink, palette.paper)
            val inkOnCard = contrastRatio(palette.ink, palette.card)
            val scheme = palette.colorScheme()

            assertTrue(
                "${themeId.name}: ink on paper contrast $inkOnPaper must be >= 4.5",
                inkOnPaper >= 4.5f,
            )
            assertTrue(
                "${themeId.name}: ink on card contrast $inkOnCard must be >= 4.5",
                inkOnCard >= 4.5f,
            )
            assertTrue(
                "${themeId.name}: colorScheme.onBackground must match palette.ink",
                scheme.onBackground == palette.ink && scheme.onSurface == palette.ink,
            )
        }
    }

    @Test
    fun onFillAndColorSchemeForegroundsRemainReadableAcrossAllSkins() {
        for (themeId in SwaraThemeId.entries) {
            val palette = SwaraPalette.preview(themeId)
            val scheme = palette.colorScheme()
            val pairs = listOf(
                "primary" to (scheme.primary to scheme.onPrimary),
                "secondary" to (scheme.secondary to scheme.onSecondary),
                "tertiary" to (scheme.tertiary to scheme.onTertiary),
                "teal/onFill" to (palette.teal to SwaraColors.onFill(palette.teal)),
                "gold/onFill" to (palette.gold to SwaraColors.onFill(palette.gold)),
                "rose/onFill" to (palette.rose to SwaraColors.onFill(palette.rose)),
                "clay/onFill" to (palette.clay to SwaraColors.onFill(palette.clay)),
            )
            for ((role, colors) in pairs) {
                val (fill, fg) = colors
                val ratio = contrastRatio(fill, fg)
                assertTrue(
                    "${themeId.name} $role contrast $ratio must be >= 4.2",
                    ratio >= 4.2f,
                )
            }
        }
    }
}
