package com.dconnect.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Button fills of spec #1 («Дизайн»): `.btn` and `.btn-accent` of `styles.css`.
 *
 * Blue is reserved for the two actions the spec allows it for — download and
 * address copy — so every other button on the screen is [DconnectButtonStyle.Neutral].
 */
internal enum class DconnectButtonStyle {
    Neutral,
    Accent,
}

/**
 * The one button of the screen (issue #16): 16 dp radius, 1 px border instead
 * of a shadow, 15 sp label — the phone twin of `.btn`. Disabled colors stay
 * Material's defaults (no palette value is invented for them).
 */
@Composable
internal fun DconnectButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: DconnectButtonStyle = DconnectButtonStyle.Neutral,
    enabled: Boolean = true,
) {
    val colors =
        when (style) {
            DconnectButtonStyle.Accent -> {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                )
            }

            DconnectButtonStyle.Neutral -> {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        // `.btn`: border-radius 16 px, padding 10 px 18 px, 1 px border, no shadow.
        shape = MaterialTheme.shapes.medium,
        colors = colors,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.labelLarge)
    }
}
