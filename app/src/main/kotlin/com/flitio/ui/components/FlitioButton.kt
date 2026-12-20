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
import com.flitio.ui.theme.FlitioColors

/**
 * Button fills of spec #1 («Дизайн»): `.btn` of `styles.css`, plus the **soft
 * family** (issues #61/#77) — a pale hue fill, a hue-tinted 1 dp border and a
 * readable label, the phone twin of a flat pastel pill.
 *
 * Blue went to the app's main action — «Добавить файл с телефона» (issue #63,
 * soft by #77, which also removed the copy-address button the spec had paired
 * with it) — so unlisted buttons are [FlitioButtonStyle.Neutral] and warnings
 * keep it too.
 */
internal enum class FlitioButtonStyle {
    /** White fill, grey `--border`, dark label — the outlined `.btn`. */
    Neutral,
    /**
     * Pale red of a destructive action (issue #61: the «Сбросить» confirm and
     * «Остановить»): `--error-soft` fill, `--error` label, error-tinted border.
     * Deliberately *not* `errorContainer` — that slot is solid `Error` with
     * white content (PR #33, `contentColorFor` invariant).
     */
    DangerSoft,
    /**
     * Pale grey (issue #77): `--surface-2` fill, `--muted` label, a muted
     * tinted border — the «Сбросить ID» pill and the dialog's «Отмена», the
     * neutral sibling of [DangerSoft].
     */
    NeutralSoft,
    /**
     * Pale blue (issue #77): `--accent-soft` fill, `--accent` label and border
     * — «Добавить файл с телефона», the main action in soft form. The label is
     * ~2.5:1 on the fill, the same band as the owner-approved ~2.9:1 of
     * [DangerSoft].
     */
    AccentSoft,
    /**
     * Pale green (issue #77): `--progress-soft` fill and a **new dark green**
     * `StartText` label — «Запустить»/«Повторить». Not `--progress`: green on
     * this fill is ~1.8:1 (the owner's #58 rejection applied to the card
     * text), not `--text` either — the owner asked for the label green (#77).
     * `StartText` = `--progress` with its hue kept and lightness lowered to
     * ~3.4:1, the same band as the red/blue labels of this family.
     */
    ProgressSoft,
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
            FlitioButtonStyle.Neutral -> {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }

            // Issues #61/#77: the fill is the palette hex, never
            // `errorContainer` (solid --error with white content, PR #33);
            // each label is the readable member of its hue family.
            FlitioButtonStyle.DangerSoft -> {
                ButtonDefaults.buttonColors(
                    containerColor = FlitioColors.ErrorSoft,
                    contentColor = MaterialTheme.colorScheme.error,
                )
            }

            FlitioButtonStyle.NeutralSoft -> {
                ButtonDefaults.buttonColors(
                    containerColor = FlitioColors.Surface2,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlitioButtonStyle.AccentSoft -> {
                ButtonDefaults.buttonColors(
                    containerColor = FlitioColors.AccentSoft,
                    contentColor = MaterialTheme.colorScheme.primary,
                )
            }

            FlitioButtonStyle.ProgressSoft -> {
                ButtonDefaults.buttonColors(
                    containerColor = FlitioColors.ProgressSoft,
                    contentColor = FlitioColors.StartText,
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
        // `.btn` / issues #61/#77: 1 dp, no shadow. Neutral keeps the grey
        // `--border`; every soft style gets a thin hue-tinted stroke — «в тон
        // фону, не яркая» — so each pill stays soft on any card behind it.
        border =
            BorderStroke(
                1.dp,
                when (style) {
                    FlitioButtonStyle.DangerSoft -> MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
                    FlitioButtonStyle.NeutralSoft -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    FlitioButtonStyle.AccentSoft -> MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                    FlitioButtonStyle.ProgressSoft -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)
                    else -> MaterialTheme.colorScheme.outline
                },
            ),
        // 12 dp, not the page's `.btn` 18: block 1 of issue #58 puts two icon
        // pills side by side on a 361 dp screen. Measured on the device — a
        // shared button is 139 dp and a label needs ~85 dp of it, so at 18 dp
        // a long label broke mid-word («Копироват / ь» with the old «Копировать»,
        // removed by #63). The same padding keeps #63's «Остановить»/
        // «Сбросить ID» pair on one line.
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
