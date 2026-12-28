package com.flitio.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The single place where the app's palette hexes live (#15): every value mirrors a `styles.css` `:root` variable — the app and the
 * PC page must render the same colours (spec #1); `PaletteTest` keeps both sides in sync. Neutrals are the owner's light base (2026-12-02).
 */
object FlitioColors {
    /** CSS `--bg`: the background behind every surface. */
    val Background = Color(0xFFF7F7F8)

    /** CSS `--surface`: cards, rows, buttons — raised content. */
    val Surface = Color(0xFFFFFFFF)

    /** CSS `--surface-2`: chips, inputs, progress track — recessed content. */
    val Surface2 = Color(0xFFF2F2F4)

    /** CSS `--text`: primary text on background/surface. */
    val Text = Color(0xFF1F1E1D)

    /** CSS `--muted`: secondary text, meta lines, placeholders. */
    val Muted = Color(0xFF6E6E73)

    /** CSS `--accent`: soft blue — download and copy-address only (spec #1). */
    val Accent = Color(0xFF6C8EF5)

    /**
     * CSS `--accent-soft`: pale blue fill of the soft «Добавить файл» pill
     * (#77) — `--accent` at ~80 % over white, like `ErrorSoft` (#61).
     */
    val AccentSoft = Color(0xFFE1E8FD)

    /** CSS `--progress`: muted green fill — the only progress indicator. */
    val Progress = Color(0xFF8FBF8F)

    /** CSS `--progress-light`: lighter green for the "done" state. */
    val ProgressLight = Color(0xFFA8D5A2)

    /**
     * CSS `--progress-soft`: pale green fill of the soft «Запустить» pill
     * (#77) — `--progress` at ~80 % over white, like `ErrorSoft` (#61).
     */
    val ProgressSoft = Color(0xFFE9F2E9)

    /**
     * CSS `--start-text`: the green label of the soft «Запустить» pill (#77, owner's call) — `--progress` #8FBF8F is only ~1.8:1 on
     * `ProgressSoft`, so the same green with lightness lowered (~3.4:1). Not dark `Text`: the owner wants a green label, not black.
     */
    val StartText = Color(0xFF4F8F4F)

    /**
     * CSS `--card-active`: pale green fill of the active connection card (#58, PR #59). The mock's `ProgressLight` #A8D5A2 was not
     * pale enough («значительно бледнее», «салатовый») — the single new hex; lives in `styles.css` too, `PaletteTest` checks both.
     */
    val CardActive = Color(0xFFE9F5E8)

    /** CSS `--error`: errors only, always with a suggested action (spec #1). */
    val Error = Color(0xFFC96A5E)

    /**
     * CSS `--error-soft`: pale red fill of a destructive *action* button (#61, «Сбросить» confirm; «Остановить» by #63) — `--error`
     * at ~80 % over white, so fill and saturated `Error` label read as one family. Not `errorContainer` (solid red, PR #33).
     */
    val ErrorSoft = Color(0xFFF4E1DF)

    /** CSS `--border`: thin borders instead of shadows (spec #1). */
    val Border = Color(0xFFE5E5E8)
}
