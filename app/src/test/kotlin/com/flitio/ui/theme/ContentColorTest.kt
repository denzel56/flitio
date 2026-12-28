package com.flitio.ui.theme

import androidx.compose.material3.contentColorFor
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #15 (found on-device, PR #33): `contentColorFor` resolves by *value* — with a white `errorContainer` the plain `Surface { Text() }` rendered error-colored text (`contentColorFor(#FFFFFF)` matched `errorContainer` before `surface`). These
 * assertions pin the invariant: white keys resolve to dark content, red keys to white — whatever order Material3 uses internally.
 */
class ContentColorTest {
    private val scheme = FlitioColorScheme

    @Test
    fun `white and background surfaces resolve to dark text`() {
        // The device bug: this returned the error color (red text on white).
        assertEquals(FlitioColors.Text, scheme.contentColorFor(FlitioColors.Surface))
        assertEquals(FlitioColors.Text, scheme.contentColorFor(FlitioColors.Background))
    }

    @Test
    fun `error colors resolve to white content like the page toast`() {
        assertEquals(FlitioColors.Surface, scheme.contentColorFor(FlitioColors.Error))
        // Same hex as `error`, so both branches must agree (see class KDoc).
        assertEquals(FlitioColors.Surface, scheme.contentColorFor(FlitioColors.Accent))
        assertEquals(FlitioColors.Surface, scheme.contentColorFor(FlitioColors.Progress))
    }

    @Test
    fun `recessed and container surfaces keep their intended content`() {
        // --surface-2: chips/inputs read as muted text (styles.css .chip).
        assertEquals(FlitioColors.Muted, scheme.contentColorFor(FlitioColors.Surface2))
        // Progress-light containers (the "done" chip) read as normal text.
        assertEquals(FlitioColors.Text, scheme.contentColorFor(FlitioColors.ProgressLight))
        // The dark inverse surface (snackbar-style strips) reads white.
        assertEquals(FlitioColors.Surface, scheme.contentColorFor(FlitioColors.Text))
    }

    @Test
    fun `no palette color falls through to Unspecified`() {
        // `else -> Color.Unspecified` would leave content color to whatever
        // is above — every palette color *used as a background* must resolve
        // inside the theme. Content-only colors (Muted, Border) are not
        // backgrounds of the design and are not part of the chain.
        val backgrounds =
            listOf(
                FlitioColors.Background,
                FlitioColors.Surface,
                FlitioColors.Surface2,
                FlitioColors.Text,
                FlitioColors.Accent,
                FlitioColors.Progress,
                FlitioColors.ProgressLight,
                FlitioColors.Error,
            )
        for (color in backgrounds) {
            assertEquals(
                "contentColorFor($color) must resolve inside the theme",
                true,
                scheme.contentColorFor(color) != Color.Unspecified,
            )
        }
    }
}
