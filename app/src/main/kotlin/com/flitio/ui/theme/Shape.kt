package com.dconnect.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Corner radii of spec #1: 16–20 dp, thin borders instead of shadows.
 *
 * Mirrors `styles.css`: rows, buttons, chips and pills use `border-radius:
 * 16px`, cards and the drop zone use `20px` — so a card has the same shape
 * on the phone and in the browser. Elevation shadows are not part of the
 * design; components outline surfaces with [DconnectColors.Border].
 *
 * Slot mapping — pick the slot by the element, not by the size (issue #15
 * review, so #16 does not have to guess):
 *
 * | Slot                    | dp | `styles.css` element         |
 * |-------------------------|----|------------------------------|
 * | `extraSmall`/`small`/`medium` | 16 | `.row`, `.btn`, `.chip`, `.pill` |
 * | `large`/`extraLarge`    | 20 | `.card`, `#drop-zone`         |
 */
val DconnectShapes =
    Shapes(
        extraSmall = RoundedCornerShape(16.dp),
        small = RoundedCornerShape(16.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(20.dp),
    )
