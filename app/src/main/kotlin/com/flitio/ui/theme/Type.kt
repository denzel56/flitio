package com.flitio.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Type scale of spec #1: sizes 28 / 24 / 20 / 15 / 13, line-height ×1.4, one
 * sans-serif — the same numbers the browser page uses (`styles.css`: h1 28,
 * h2 20, body 15, meta/chips/labels 13, `line-height: 1.4`), **plus 24**:
 * the PR #59 review asked for the connection-card address to be bigger than
 * the h2 step and still fit on one line, so `headlineSmall` became 24 (it is
 * used by that address alone — verified by grep).
 *
 * Weights follow the page as well: 600 for headings (CSS `h1`–`h3`),
 * 400 for body and labels (CSS `body`, `.btn`, `.chip`).
 *
 * Every Material3 slot — base and `…Emphasized` — is pinned to this scale so
 * no default size (57/45/36/32/24/22/16/14/12/11) can leak into the UI
 * (issue #15: no font sizes hardcoded in `@Composable`, only the theme).
 */
val FlitioTypography =
    Typography(
        // Display: unused in the MVP, pinned to the top of the scale.
        displayLarge = scale(28, FontWeight.SemiBold),
        displayMedium = scale(28, FontWeight.SemiBold),
        displaySmall = scale(28, FontWeight.SemiBold),
        // Headings: CSS h1 (28) and h2 (20). `headlineSmall` is 24, not 20:
        // it is the connection-card address, which must stay on one line —
        // measured on the device `flitio-<id>.local:17321` is 210 dp at 20 sp
        // and 294 dp at 28 sp against 289 dp of card width, so 24 sp (252 dp)
        // is the largest step that fits (issue #58 / PR #59 review).
        headlineLarge = scale(28, FontWeight.SemiBold),
        headlineMedium = scale(28, FontWeight.SemiBold),
        headlineSmall = scale(24, FontWeight.SemiBold),
        // Titles: CSS h2 (20), h3 (15) and the small 13 label-title.
        titleLarge = scale(20, FontWeight.SemiBold),
        titleMedium = scale(15, FontWeight.SemiBold),
        titleSmall = scale(13, FontWeight.SemiBold),
        // Body: CSS body (15) and .meta (13).
        bodyLarge = scale(15, FontWeight.Normal),
        bodyMedium = scale(15, FontWeight.Normal),
        bodySmall = scale(13, FontWeight.Normal),
        // Labels: CSS .btn (15), .btn-sm/.chip/.pill (13).
        labelLarge = scale(15, FontWeight.Normal),
        labelMedium = scale(13, FontWeight.Normal),
        labelSmall = scale(13, FontWeight.Normal),
        // Emphasized variants: same size, weight 600 — the only heavier weight
        // the scale uses (CSS has no other weight than 400/600).
        displayLargeEmphasized = scale(28, FontWeight.SemiBold),
        displayMediumEmphasized = scale(28, FontWeight.SemiBold),
        displaySmallEmphasized = scale(28, FontWeight.SemiBold),
        headlineLargeEmphasized = scale(28, FontWeight.SemiBold),
        headlineMediumEmphasized = scale(28, FontWeight.SemiBold),
        headlineSmallEmphasized = scale(20, FontWeight.SemiBold),
        titleLargeEmphasized = scale(20, FontWeight.SemiBold),
        titleMediumEmphasized = scale(15, FontWeight.SemiBold),
        titleSmallEmphasized = scale(13, FontWeight.SemiBold),
        bodyLargeEmphasized = scale(15, FontWeight.SemiBold),
        bodyMediumEmphasized = scale(15, FontWeight.SemiBold),
        bodySmallEmphasized = scale(13, FontWeight.SemiBold),
        labelLargeEmphasized = scale(15, FontWeight.SemiBold),
        labelMediumEmphasized = scale(13, FontWeight.SemiBold),
        labelSmallEmphasized = scale(13, FontWeight.SemiBold),
    )

/** One point of the scale: sans-serif, size in sp, line-height = size × 1.4. */
private fun scale(
    size: Int,
    weight: FontWeight,
): TextStyle =
    TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = size.sp,
        lineHeight = (size * 1.4).sp,
        fontWeight = weight,
    )
