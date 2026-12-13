package com.dconnect.ui.theme

import androidx.compose.material3.contentColorFor
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #15 (found during the on-device check, PR #33): `contentColorFor`
 * resolves a background color to its content color by *value* — when two
 * roles share one hex, the first matching branch of the chain wins. With a
 * white `errorContainer` the plain `Surface { Text() }` of the stub rendered
 * error-colored text, because `contentColorFor(#FFFFFF)` matched
 * `errorContainer -> onErrorContainer` before `surface -> onSurface`.
 *
 * These assertions pin the invariant: every palette color used as a surface
 * background resolves to the content color the design intends — white keys
 * to dark text, red keys to white content, and so on — regardless of the
 * order Material3 uses internally.
 */
class ContentColorTest {
    private val scheme = DconnectColorScheme

    @Test
    fun `white and background surfaces resolve to dark text`() {
        // The device bug: this returned the error color (red text on white).
        assertEquals(DconnectColors.Text, scheme.contentColorFor(DconnectColors.Surface))
        assertEquals(DconnectColors.Text, scheme.contentColorFor(DconnectColors.Background))
    }

    @Test
    fun `error colors resolve to white content like the page toast`() {
        assertEquals(DconnectColors.Surface, scheme.contentColorFor(DconnectColors.Error))
        // Same hex as `error`, so both branches must agree (see class KDoc).
        assertEquals(DconnectColors.Surface, scheme.contentColorFor(DconnectColors.Accent))
        assertEquals(DconnectColors.Surface, scheme.contentColorFor(DconnectColors.Progress))
    }

    @Test
    fun `recessed and container surfaces keep their intended content`() {
        // --surface-2: chips/inputs read as muted text (styles.css .chip).
        assertEquals(DconnectColors.Muted, scheme.contentColorFor(DconnectColors.Surface2))
        // Progress-light containers (the "done" chip) read as normal text.
        assertEquals(DconnectColors.Text, scheme.contentColorFor(DconnectColors.ProgressLight))
        // The dark inverse surface (snackbar-style strips) reads white.
        assertEquals(DconnectColors.Surface, scheme.contentColorFor(DconnectColors.Text))
    }

    @Test
    fun `no palette color falls through to Unspecified`() {
        // `else -> Color.Unspecified` would leave content color to whatever
        // is above — every palette color *used as a background* must resolve
        // inside the theme. Content-only colors (Muted, Border) are not
        // backgrounds of the design and are not part of the chain.
        val backgrounds =
            listOf(
                DconnectColors.Background,
                DconnectColors.Surface,
                DconnectColors.Surface2,
                DconnectColors.Text,
                DconnectColors.Accent,
                DconnectColors.Progress,
                DconnectColors.ProgressLight,
                DconnectColors.Error,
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
