package com.flitio.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Type scale of spec #1: 28 / 24 / 20 / 15 / 13 sp, line-height ×1.4, one sans-serif — same numbers as `styles.css`, **plus 24** for
 * the connection-card address (PR #59: one line, 24 sp fits 289 dp); 600 headings / 400 body; every slot pinned so no default leaks (#15).
 */
val FlitioTypography =
    Typography(
        // Display: unused in the MVP, pinned to the top of the scale.
        displayLarge = scale(28, FontWeight.SemiBold),
        displayMedium = scale(28, FontWeight.SemiBold),
        displaySmall = scale(28, FontWeight.SemiBold),
        // Headings: CSS h1 (28) and h2 (20). `headlineSmall` is 24 — the
        // connection-card address must stay on one line (24 sp fits the 289 dp
        // card, #58 / PR #59).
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
