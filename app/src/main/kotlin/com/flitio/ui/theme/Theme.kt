package com.flitio.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/**
 * Fixed light [ColorScheme] assembled from [FlitioColors] (issue #15).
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
 *   [FlitioColors.Border]).
 *
 * Internal (not private) so unit tests can assert the `contentColorFor`
 * invariants — see `ContentColorTest`.
 */
internal val FlitioColorScheme =
    lightColorScheme(
        primary = FlitioColors.Accent,
        onPrimary = FlitioColors.Surface,
        primaryContainer = FlitioColors.Accent,
        onPrimaryContainer = FlitioColors.Surface,
        inversePrimary = FlitioColors.Accent,
        secondary = FlitioColors.Progress,
        onSecondary = FlitioColors.Surface,
        // Pale green of the *active* connection card (issue #58 / PR #59):
        // #A8D5A2 read as a solid block, the owner asked for «значительно
        // бледнее» → the one new hex, --card-active. `onSecondaryContainer`
        // stays the dark text colour, ~14:1 on it.
        secondaryContainer = FlitioColors.CardActive,
        onSecondaryContainer = FlitioColors.Text,
        // Spec #1 defines no third hue: the green family mirrors `secondary`
        // so the default terracotta `tertiary` cannot leak into the UI.
        tertiary = FlitioColors.Progress,
        onTertiary = FlitioColors.Surface,
        tertiaryContainer = FlitioColors.ProgressLight,
        onTertiaryContainer = FlitioColors.Text,
        background = FlitioColors.Background,
        onBackground = FlitioColors.Text,
        surface = FlitioColors.Surface,
        onSurface = FlitioColors.Text,
        surfaceVariant = FlitioColors.Surface2,
        onSurfaceVariant = FlitioColors.Muted,
        // Inverse surface = the dark text color: snackbar-style dark strips
        // stay on the palette instead of introducing a new dark surface.
        inverseSurface = FlitioColors.Text,
        inverseOnSurface = FlitioColors.Surface,
        // Solid error keeps the error family unambiguous for contentColorFor
        // (found on the device, PR #33): with a *white* errorContainer,
        // contentColorFor(#FFFFFF) matched errorContainer before surface and
        // a plain `Surface { Text() }` rendered error-colored text. Red keys
        // now always resolve to white content and white keys to dark content,
        // whatever order the chain uses. The page puts error *text* on white
        // surfaces via an explicit color, not via errorContainer.
        error = FlitioColors.Error,
        onError = FlitioColors.Surface,
        errorContainer = FlitioColors.Error,
        onErrorContainer = FlitioColors.Surface,
        // One border color for both outline roles — CSS `--border`.
        outline = FlitioColors.Border,
        outlineVariant = FlitioColors.Border,
        // Modal scrim: the dark palette neutral instead of pure black.
        scrim = FlitioColors.Text,
        // Surface containers: cards and rows are white on the app background,
        // the higher containers are the `--surface-2` chip/input color.
        surfaceBright = FlitioColors.Surface,
        surfaceDim = FlitioColors.Background,
        surfaceContainerLowest = FlitioColors.Surface,
        surfaceContainerLow = FlitioColors.Surface,
        surfaceContainer = FlitioColors.Surface,
        surfaceContainerHigh = FlitioColors.Surface2,
        surfaceContainerHighest = FlitioColors.Surface2,
        // Fixed (theme-independent) accents: the palette has no separate
        // light variants, so the family colors are reused.
        primaryFixed = FlitioColors.Accent,
        primaryFixedDim = FlitioColors.Accent,
        onPrimaryFixed = FlitioColors.Surface,
        onPrimaryFixedVariant = FlitioColors.Surface,
        secondaryFixed = FlitioColors.ProgressLight,
        secondaryFixedDim = FlitioColors.ProgressLight,
        onSecondaryFixed = FlitioColors.Text,
        onSecondaryFixedVariant = FlitioColors.Text,
        tertiaryFixed = FlitioColors.ProgressLight,
        tertiaryFixedDim = FlitioColors.ProgressLight,
        onTertiaryFixed = FlitioColors.Text,
        onTertiaryFixedVariant = FlitioColors.Text,
    )

/**
 * The app-wide theme (issue #15): fixed light palette, the 28/20/15/13 type
 * scale and the 16–20 dp radii. `MainActivity` wraps the whole UI in it, so
 * every composable reads colors, text styles and shapes from the theme —
 * nothing is hardcoded in `@Composable`.
 */
@Composable
fun FlitioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FlitioColorScheme,
        typography = FlitioTypography,
        shapes = FlitioShapes,
        content = content,
    )
}
