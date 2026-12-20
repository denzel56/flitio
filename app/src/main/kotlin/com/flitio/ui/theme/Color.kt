package com.flitio.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * The single place where the app's palette hexes live (issue #15: "Hex
 * constants — in one place").
 *
 * Every value mirrors one CSS variable of the browser page (`styles.css`,
 * `:root`): the phone app and the page opened on the PC must render the same
 * colours (spec #1, "Дизайн"). `PaletteTest` keeps the two sides in sync —
 * changing a hex here without changing the CSS variable (or vice versa)
 * fails the build.
 *
 * Note on the neutrals: issue #15 quotes the pre-update base
 * (#FAF9F5/#F2F1EC/#6B6A67/#E6E4DC). The owner replaced it in spec #1
 * (comment of 2026-12-02, from the PR #24 review) with the light neutrals
 * below; accent #6C8EF5, progress #8FBF8F/#A8D5A2 and error #C96A5E keep
 * their original spec hexes. The values are what the spec fixes — this file
 * only gives them a name.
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
     * CSS `--accent-soft`: pale blue fill of the soft «Добавить файл с телефона»
     * pill (issue #77) — `--accent` at ~80 % transparency over white, the same
     * derivation as `ErrorSoft` (#61).
     */
    val AccentSoft = Color(0xFFE1E8FD)

    /** CSS `--progress`: muted green fill — the only progress indicator. */
    val Progress = Color(0xFF8FBF8F)

    /** CSS `--progress-light`: lighter green for the "done" state. */
    val ProgressLight = Color(0xFFA8D5A2)

    /**
     * CSS `--progress-soft`: pale green fill of the soft «Запустить» pill
     * (issue #77) — `--progress` at ~80 % transparency over white, the same
     * derivation as `ErrorSoft` (#61).
     */
    val ProgressSoft = Color(0xFFE9F2E9)

    /**
     * CSS `--start-text`: the green label of the soft «Запустить» pill
     * (issue #77, owner's call). `--progress` #8FBF8F on `ProgressSoft` is
     * only ~1.8:1, so this is the same green with its lightness lowered —
     * ~3.4:1, the band of the red/blue labels of the soft family. Not the
     * dark `Text`: the owner wants the label green, not black (#77).
     */
    val StartText = Color(0xFF4F8F4F)

    /**
     * CSS `--card-active`: pale green fill of the active connection card
     * (issue #58, PR #59 review). The mock used `ProgressLight` #A8D5A2,
     * which the owner judged not pale enough («значительно бледнее», «салатовый»);
     * no existing palette value is a paler green, so this is the single new
     * hex — it lives in `styles.css` too and `PaletteTest` checks both sides.
     */
    val CardActive = Color(0xFFE9F5E8)

    /** CSS `--error`: errors only, always with a suggested action (spec #1). */
    val Error = Color(0xFFC96A5E)

    /**
     * CSS `--error-soft`: pale red fill of a destructive *action* button
     * (issue #61 — the «Сбросить» confirm of the reset dialog, later also
     * «Остановить» by #63). It is `--error` at ~80 % transparency over white
     * (≈ #F4E1DF), so the pair reads as one red family: the fill here, the
     * saturated `Error` as the label. Not `errorContainer` — that slot is the
     * solid `Error` with white content on purpose (PR #33, `contentColorFor`).
     */
    val ErrorSoft = Color(0xFFF4E1DF)

    /** CSS `--border`: thin borders instead of shadows (spec #1). */
    val Border = Color(0xFFE5E5E8)
}
