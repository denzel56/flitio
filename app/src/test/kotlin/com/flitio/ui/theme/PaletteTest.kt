package com.flitio.ui.theme

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Issue #15: the phone app and the browser page must render the same
 * palette. `styles.css` holds the hexes for the page, [FlitioColors] the
 * same hexes for Compose (spec #1, "Дизайн": "Одинаковая палитра в
 * Compose-теме и в styles.css"). This test fails when either side changes
 * without the other.
 */
@RunWith(RobolectricTestRunner::class)
class PaletteTest {
    private val css: String
        get() =
            ApplicationProvider
                .getApplicationContext<Application>()
                .assets
                .open("styles.css")
                .bufferedReader()
                .use { it.readText() }

    @Test
    fun `compose palette matches the css variables of the page`() {
        val styles = css
        val expected =
            mapOf(
                "--bg" to FlitioColors.Background,
                "--surface" to FlitioColors.Surface,
                "--surface-2" to FlitioColors.Surface2,
                "--text" to FlitioColors.Text,
                "--muted" to FlitioColors.Muted,
                "--accent" to FlitioColors.Accent,
                "--progress" to FlitioColors.Progress,
                "--progress-light" to FlitioColors.ProgressLight,
                // Issue #58 / PR #59: one new hex for the active card fill.
                "--card-active" to FlitioColors.CardActive,
                "--error" to FlitioColors.Error,
                "--border" to FlitioColors.Border,
            )

        for ((variable, color) in expected) {
            // The colon after the name keeps `--surface` from matching the
            // definition of `--surface-2` (same for `--progress`).
            val match = Regex("""$variable:\s*#([0-9a-fA-F]{6})""").find(styles)
            assertNotNull("styles.css must define $variable", match)
            val hex = match!!.groupValues[1]
            val fromCss = Color(0xFF000000 or hex.toLong(16))
            assertEquals(
                "$variable differs between styles.css and FlitioColors",
                fromCss,
                color,
            )
        }
    }
}
