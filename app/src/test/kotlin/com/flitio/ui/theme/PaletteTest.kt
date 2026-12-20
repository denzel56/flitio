package com.flitio.ui.theme

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.flitio.R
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
                // Issue #77: pale tints of the soft button family.
                "--accent-soft" to FlitioColors.AccentSoft,
                "--progress" to FlitioColors.Progress,
                "--progress-light" to FlitioColors.ProgressLight,
                "--progress-soft" to FlitioColors.ProgressSoft,
                "--start-text" to FlitioColors.StartText,
                // Issue #58 / PR #59: one new hex for the active card fill.
                "--card-active" to FlitioColors.CardActive,
                "--error" to FlitioColors.Error,
                // Issue #61: one new hex for the pale-red action button.
                "--error-soft" to FlitioColors.ErrorSoft,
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

    /**
     * Issue #48: `colors.xml` carries the accent for the notification
     * `setColor` — a third copy of the hex that must not drift from the
     * palette (`--accent` / [FlitioColors.Accent]).
     */
    @Test
    fun `colors xml accent matches the compose palette`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        assertEquals(
            FlitioColors.Accent.toArgb(),
            ContextCompat.getColor(context, R.color.accent),
        )
    }
}
