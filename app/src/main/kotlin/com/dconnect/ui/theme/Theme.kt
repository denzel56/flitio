package com.dconnect.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/**
 * Fixed light [ColorScheme] assembled from [DconnectColors] (issue #15).
 *
 * - **Dynamic color (Material You) is off**: `dynamicLightColorScheme` would
 *   replace the palette with wallpaper-derived colors on Android 12+ and the
 *   app would stop matching the browser page (spec #1 fixes the hexes).
 * - **Light only**: the spec has no dark theme — there is no
 *   `darkColorScheme` and no `isSystemInDarkTheme()` switch.
 * - Every role carries a palette color, so no Material default (the purple
 *   `primary`, the pink `errorContainer`, …) can appear anywhere in the UI.
 * - No elevation tint is used in the design: spec #1 wants thin borders
 *   instead of shadows (the components of #16 outline surfaces with
 *   [DconnectColors.Border]).
 *
 * Internal (not private) so unit tests can assert the `contentColorFor`
 * invariants — see `ContentColorTest`.
 */
internal val DconnectColorScheme =
    lightColorScheme(
        primary = DconnectColors.Accent,
        onPrimary = DconnectColors.Surface,
        primaryContainer = DconnectColors.Accent,
        onPrimaryContainer = DconnectColors.Surface,
        inversePrimary = DconnectColors.Accent,
        secondary = DconnectColors.Progress,
        onSecondary = DconnectColors.Surface,
        secondaryContainer = DconnectColors.ProgressLight,
        onSecondaryContainer = DconnectColors.Text,
        // Spec #1 defines no third hue: the green family mirrors `secondary`
        // so the default terracotta `tertiary` cannot leak into the UI.
        tertiary = DconnectColors.Progress,
        onTertiary = DconnectColors.Surface,
        tertiaryContainer = DconnectColors.ProgressLight,
        onTertiaryContainer = DconnectColors.Text,
        background = DconnectColors.Background,
        onBackground = DconnectColors.Text,
        surface = DconnectColors.Surface,
        onSurface = DconnectColors.Text,
        surfaceVariant = DconnectColors.Surface2,
        onSurfaceVariant = DconnectColors.Muted,
        // Inverse surface = the dark text color: snackbar-style dark strips
        // stay on the palette instead of introducing a new dark surface.
        inverseSurface = DconnectColors.Text,
        inverseOnSurface = DconnectColors.Surface,
        // Solid error keeps the error family unambiguous for contentColorFor
        // (found on the device, PR #33): with a *white* errorContainer,
        // contentColorFor(#FFFFFF) matched errorContainer before surface and
        // a plain `Surface { Text() }` rendered error-colored text. Red keys
        // now always resolve to white content and white keys to dark content,
        // whatever order the chain uses. The page puts error *text* on white
        // surfaces via an explicit color, not via errorContainer.
        error = DconnectColors.Error,
        onError = DconnectColors.Surface,
        errorContainer = DconnectColors.Error,
        onErrorContainer = DconnectColors.Surface,
        // One border color for both outline roles — CSS `--border`.
        outline = DconnectColors.Border,
        outlineVariant = DconnectColors.Border,
        // Modal scrim: the dark palette neutral instead of pure black.
        scrim = DconnectColors.Text,
        // Surface containers: cards and rows are white on the app background,
        // the higher containers are the `--surface-2` chip/input color.
        surfaceBright = DconnectColors.Surface,
        surfaceDim = DconnectColors.Background,
        surfaceContainerLowest = DconnectColors.Surface,
        surfaceContainerLow = DconnectColors.Surface,
        surfaceContainer = DconnectColors.Surface,
        surfaceContainerHigh = DconnectColors.Surface2,
        surfaceContainerHighest = DconnectColors.Surface2,
        // Fixed (theme-independent) accents: the palette has no separate
        // light variants, so the family colors are reused.
        primaryFixed = DconnectColors.Accent,
        primaryFixedDim = DconnectColors.Accent,
        onPrimaryFixed = DconnectColors.Surface,
        onPrimaryFixedVariant = DconnectColors.Surface,
        secondaryFixed = DconnectColors.ProgressLight,
        secondaryFixedDim = DconnectColors.ProgressLight,
        onSecondaryFixed = DconnectColors.Text,
        onSecondaryFixedVariant = DconnectColors.Text,
        tertiaryFixed = DconnectColors.ProgressLight,
        tertiaryFixedDim = DconnectColors.ProgressLight,
        onTertiaryFixed = DconnectColors.Text,
        onTertiaryFixedVariant = DconnectColors.Text,
    )

/**
 * The app-wide theme (issue #15): fixed light palette, the 28/20/15/13 type
 * scale and the 16–20 dp radii. `MainActivity` wraps the whole UI in it, so
 * every composable reads colors, text styles and shapes from the theme —
 * nothing is hardcoded in `@Composable`.
 */
@Composable
fun DconnectTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DconnectColorScheme,
        typography = DconnectTypography,
        shapes = DconnectShapes,
        content = content,
    )
}
