package com.flitio.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Corner radii of spec #1: 16–20 dp, thin borders instead of shadows. Mirrors `styles.css`: rows/buttons/chips/pills `16px`, cards
 * and the drop zone `20px`. Pick the slot by the element, not by the size (#15 review): small/medium = `.row`/`.btn`, large = `.card`.
 */
val FlitioShapes =
    Shapes(
        extraSmall = RoundedCornerShape(16.dp),
        small = RoundedCornerShape(16.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(20.dp),
        extraLarge = RoundedCornerShape(20.dp),
    )
