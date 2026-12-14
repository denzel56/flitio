package com.flitio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Button fills of spec #1 («Дизайн»): `.btn` and `.btn-accent` of `styles.css`.
 *
 * Blue is reserved for the two actions the spec allows it for — download and
 * address copy — so every other button on the screen is [FlitioButtonStyle.Neutral].
 */
internal enum class FlitioButtonStyle {
    Neutral,
    Accent,
}

/**
 * The one button of the screen (issue #16): 16 dp radius, 1 px border instead
 * of a shadow, 15 sp label — the phone twin of `.btn`. Disabled colors stay
 * Material's defaults (no palette value is invented for them).
 *
 * [icon] (issue #58) is a leading Material icon from the Compose BOM; it is
 * **decorative** — every call site pairs it with a text label, so it carries
 * no `contentDescription` and TalkBack reads the label only.
 */
@Composable
internal fun FlitioButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: FlitioButtonStyle = FlitioButtonStyle.Neutral,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val colors =
        when (style) {
            FlitioButtonStyle.Accent -> {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                )
            }

            FlitioButtonStyle.Neutral -> {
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
        // 12 dp, not the page's `.btn` 18: block 1 of issue #58 puts two icon
        // pills side by side on a 361 dp screen. Measured on the device — a
        // shared button is 139 dp and «Копировать» needs ~85 dp, so at 18 dp
        // the label broke mid-word («Копироват / ь»).
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        // A button label is one line — it must never break inside a word.
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
