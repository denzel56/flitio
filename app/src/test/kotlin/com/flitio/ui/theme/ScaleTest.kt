package com.dconnect.ui.theme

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
 * Issue #15: the type scale (28/20/15/13, line-height ×1.4, one sans-serif)
 * and the corner radii (16–20 dp) must not drift — they are the same
 * numbers the browser page uses (`styles.css`). [PaletteTest] guards the
 * colors; this test guards the sizes, so an accidental edit or a slot left
 * at a Material default (57/45/36/24/22/16/14/12/11 sp) fails the build.
 *
 * Plain JUnit: the values are pure Compose primitives, no Android runtime
 * needed.
 */
class ScaleTest {
    /** Every Typography slot by name — all 30 (base and `…Emphasized`). */
    private val typeSlots: Map<String, TextStyle> =
        mapOf(
            "displayLarge" to DconnectTypography.displayLarge,
            "displayMedium" to DconnectTypography.displayMedium,
            "displaySmall" to DconnectTypography.displaySmall,
            "headlineLarge" to DconnectTypography.headlineLarge,
            "headlineMedium" to DconnectTypography.headlineMedium,
            "headlineSmall" to DconnectTypography.headlineSmall,
            "titleLarge" to DconnectTypography.titleLarge,
            "titleMedium" to DconnectTypography.titleMedium,
            "titleSmall" to DconnectTypography.titleSmall,
            "bodyLarge" to DconnectTypography.bodyLarge,
            "bodyMedium" to DconnectTypography.bodyMedium,
            "bodySmall" to DconnectTypography.bodySmall,
            "labelLarge" to DconnectTypography.labelLarge,
            "labelMedium" to DconnectTypography.labelMedium,
            "labelSmall" to DconnectTypography.labelSmall,
            "displayLargeEmphasized" to DconnectTypography.displayLargeEmphasized,
            "displayMediumEmphasized" to DconnectTypography.displayMediumEmphasized,
            "displaySmallEmphasized" to DconnectTypography.displaySmallEmphasized,
            "headlineLargeEmphasized" to DconnectTypography.headlineLargeEmphasized,
            "headlineMediumEmphasized" to DconnectTypography.headlineMediumEmphasized,
            "headlineSmallEmphasized" to DconnectTypography.headlineSmallEmphasized,
            "titleLargeEmphasized" to DconnectTypography.titleLargeEmphasized,
            "titleMediumEmphasized" to DconnectTypography.titleMediumEmphasized,
            "titleSmallEmphasized" to DconnectTypography.titleSmallEmphasized,
            "bodyLargeEmphasized" to DconnectTypography.bodyLargeEmphasized,
            "bodyMediumEmphasized" to DconnectTypography.bodyMediumEmphasized,
            "bodySmallEmphasized" to DconnectTypography.bodySmallEmphasized,
            "labelLargeEmphasized" to DconnectTypography.labelLargeEmphasized,
            "labelMediumEmphasized" to DconnectTypography.labelMediumEmphasized,
            "labelSmallEmphasized" to DconnectTypography.labelSmallEmphasized,
        )

    @Test
    fun `every typography slot stays on the 28-20-15-13 scale with line height 1_4`() {
        val scale = setOf(28.sp, 20.sp, 15.sp, 13.sp)
        // lineHeight = fontSize × 1.4 (spec #1): 28→39.2, 20→28, 15→21, 13→18.2
        val lineHeightBySize = mapOf(28.sp to 39.2.sp, 20.sp to 28.sp, 15.sp to 21.sp, 13.sp to 18.2.sp)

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
        assertEquals(FontWeight.SemiBold, DconnectTypography.headlineMedium.fontWeight)
        assertEquals(FontWeight.SemiBold, DconnectTypography.titleLarge.fontWeight)
        assertEquals(FontWeight.Normal, DconnectTypography.bodyMedium.fontWeight)
        assertEquals(FontWeight.Normal, DconnectTypography.labelLarge.fontWeight)
        // Emphasized variants are the only step up: same size, weight 600.
        assertEquals(FontWeight.SemiBold, DconnectTypography.bodyMediumEmphasized.fontWeight)
    }

    @Test
    fun `shape slots match the page radii 16 and 20 dp`() {
        // styles.css: .row/.btn/.chip/.pill = 16px, .card/#drop-zone = 20px.
        assertEquals(RoundedCornerShape(16.dp), DconnectShapes.extraSmall)
        assertEquals(RoundedCornerShape(16.dp), DconnectShapes.small)
        assertEquals(RoundedCornerShape(16.dp), DconnectShapes.medium)
        assertEquals(RoundedCornerShape(20.dp), DconnectShapes.large)
        assertEquals(RoundedCornerShape(20.dp), DconnectShapes.extraLarge)
    }
}
