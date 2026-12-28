package com.flitio.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #15: the type scale (28/24/20/15/13, ×1.4, one sans-serif) and the corner radii (16–20 dp) must not drift — the same
 * numbers the browser page uses. [PaletteTest] guards colors, this sizes. **24 is owner-directed, not drift** (PR #59): it carries the address alone; `styles.css` stays at h2 20. Plain JUnit.
 */
class ScaleTest {
    /** Every Typography slot by name — all 30 (base and `…Emphasized`). */
    private val typeSlots: Map<String, TextStyle> =
        mapOf(
            "displayLarge" to FlitioTypography.displayLarge,
            "displayMedium" to FlitioTypography.displayMedium,
            "displaySmall" to FlitioTypography.displaySmall,
            "headlineLarge" to FlitioTypography.headlineLarge,
            "headlineMedium" to FlitioTypography.headlineMedium,
            "headlineSmall" to FlitioTypography.headlineSmall,
            "titleLarge" to FlitioTypography.titleLarge,
            "titleMedium" to FlitioTypography.titleMedium,
            "titleSmall" to FlitioTypography.titleSmall,
            "bodyLarge" to FlitioTypography.bodyLarge,
            "bodyMedium" to FlitioTypography.bodyMedium,
            "bodySmall" to FlitioTypography.bodySmall,
            "labelLarge" to FlitioTypography.labelLarge,
            "labelMedium" to FlitioTypography.labelMedium,
            "labelSmall" to FlitioTypography.labelSmall,
            "displayLargeEmphasized" to FlitioTypography.displayLargeEmphasized,
            "displayMediumEmphasized" to FlitioTypography.displayMediumEmphasized,
            "displaySmallEmphasized" to FlitioTypography.displaySmallEmphasized,
            "headlineLargeEmphasized" to FlitioTypography.headlineLargeEmphasized,
            "headlineMediumEmphasized" to FlitioTypography.headlineMediumEmphasized,
            "headlineSmallEmphasized" to FlitioTypography.headlineSmallEmphasized,
            "titleLargeEmphasized" to FlitioTypography.titleLargeEmphasized,
            "titleMediumEmphasized" to FlitioTypography.titleMediumEmphasized,
            "titleSmallEmphasized" to FlitioTypography.titleSmallEmphasized,
            "bodyLargeEmphasized" to FlitioTypography.bodyLargeEmphasized,
            "bodyMediumEmphasized" to FlitioTypography.bodyMediumEmphasized,
            "bodySmallEmphasized" to FlitioTypography.bodySmallEmphasized,
            "labelLargeEmphasized" to FlitioTypography.labelLargeEmphasized,
            "labelMediumEmphasized" to FlitioTypography.labelMediumEmphasized,
            "labelSmallEmphasized" to FlitioTypography.labelSmallEmphasized,
        )

    @Test
    fun `every typography slot stays on the 28-24-20-15-13 scale with line height 1_4`() {
        val scale = setOf(28.sp, 24.sp, 20.sp, 15.sp, 13.sp)
        // lineHeight = fontSize × 1.4 (spec #1): 28→39.2, 24→33.6, 20→28, 15→21, 13→18.2
        val lineHeightBySize =
            mapOf(
                28.sp to 39.2.sp,
                24.sp to 33.6.sp,
                20.sp to 28.sp,
                15.sp to 21.sp,
                13.sp to 18.2.sp,
            )

        for ((name, style) in typeSlots) {
            assertTrue("$name: fontSize ${style.fontSize} is off-scale", style.fontSize in scale)
            assertEquals(
                "$name: lineHeight must be fontSize × 1.4",
                lineHeightBySize.getValue(style.fontSize),
                style.lineHeight,
            )
            assertEquals(
                "$name: the one sans-serif of the spec",
                FontFamily.SansSerif,
                style.fontFamily,
            )
        }
    }

    @Test
    fun `heading is 600 and body is 400 like the css page`() {
        // styles.css: h1–h3 use font-weight 600, body and .meta use 400.
        assertEquals(FontWeight.SemiBold, FlitioTypography.headlineMedium.fontWeight)
        assertEquals(FontWeight.SemiBold, FlitioTypography.titleLarge.fontWeight)
        assertEquals(FontWeight.Normal, FlitioTypography.bodyMedium.fontWeight)
        assertEquals(FontWeight.Normal, FlitioTypography.labelLarge.fontWeight)
        // Emphasized variants are the only step up: same size, weight 600.
        assertEquals(FontWeight.SemiBold, FlitioTypography.bodyMediumEmphasized.fontWeight)
    }

    @Test
    fun `shape slots match the page radii 16 and 20 dp`() {
        // styles.css: .row/.btn/.chip/.pill = 16px, .card/#drop-zone = 20px.
        assertEquals(RoundedCornerShape(16.dp), FlitioShapes.extraSmall)
        assertEquals(RoundedCornerShape(16.dp), FlitioShapes.small)
        assertEquals(RoundedCornerShape(16.dp), FlitioShapes.medium)
        assertEquals(RoundedCornerShape(20.dp), FlitioShapes.large)
        assertEquals(RoundedCornerShape(20.dp), FlitioShapes.extraLarge)
    }
}
