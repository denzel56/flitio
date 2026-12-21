package com.flitio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.flitio.R
import com.flitio.network.Addresses
import com.flitio.server.ServerErrorCode
import com.flitio.server.ServerStatus

/**
 * Block 1 of the screen redesign (issue #58): one **connection card** that
 * merges the old `StatusCard` and `AddressCard` — status indicator, the
 * `.local` address large, `IP:port` under it and the action row in
 * one card. `AddressCard.kt` is gone; its dialog moved here.
 *
 * The action row (issue #63, variant A) carries the **server control** and
 * «Сбросить ID». The old full-width pill of #58 block 2 moved here, and the
 * «Копировать» button is gone (owner's call in #63) — the row is visible in
 * *every* state, because `Idle`/`Error` have no address to show but still
 * need «Запустить»/«Повторить» (spec FR-1.4). «Сбросить ID» itself shows
 * only while `Running` (issue #77): there is nothing to reset without an
 * address, and the owner asked for it gone when the server is stopped.
 *
 * Colour follows the state (owner's decisions — #58 and the PR #59 review):
 * `Running` paints the card **`secondaryContainer` — `--card-active`
 * `#E9F5E8`, a pale green — with a `secondary` (#8FBF8F) border**. The mock's
 * #A8D5A2 read as a solid salad block on the device, so the owner asked for
 * «значительно бледнее» / «салатовый»; the palette had no paler green, which
 * makes this **one new hex** (`--card-active` in `styles.css`, `CardActive` in
 * `FlitioColors`, both enforced by `PaletteTest`) — surfaced for spec #1
 * rather than slipped in. Every other state is neutral grey
 * (`surfaceContainerHigh` + `outline`) — never red.
 *
 * The `Running` label is the new `status_active` («Активен») in **dark** text
 * (#58 question 2, answer «А»): `--progress` #8FBF8F is 1.9:1 on the pale
 * green and was 1.27:1 on #A8D5A2 — unreadable either way. The green of the
 * state is carried by the indicator disc instead.
 *
 * The large line carries **the port** — `flitio-<id>.local:<port>` (#54: an
 * address without a port does not open). It is `headlineSmall` (24 sp)
 * with `maxLines = 1` — one line, as the owner asked: the id is a fixed 4
 * chars, so the string is always 23 characters; measured on the device it is
 * 210 dp at 20 sp and 294 dp at 28 sp against the 289 dp the card gives, so
 * 24 sp (252 dp) is the largest step of the scale that fits. Without mDNS the
 * line falls back to `IP:port` with the hint of FR-1.2.
 *
 * Long-press on the address still opens «Сбросить ID» — kept as a second path
 * next to the now-visible button (#47).
 *
 * Issue #79: while Wi-Fi is off the address slot is **not** an address — a
 * mobile-network IP would be one the computer cannot open. `Addresses.wifiOff`
 * (fed by `NetworkMonitor.wifiState`) swaps the whole block for
 * [WifiOffLine]: «Включите Wi-Fi» plus the reason. The flag rides the same
 * StateFlow as the address, so toggling Wi-Fi re-renders the card without a
 * server or app restart.
 */
@Composable
internal fun StatusCard(
    status: ServerStatus,
    onResetId: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = status is ServerStatus.Running
    val addresses = (status as? ServerStatus.Running)?.addresses

    // The large line: `.local:port` while the name is advertised, `IP:port`
    // otherwise, `null` when there is nothing a user could open at all — then
    // the card shows the status only (spec FR-1.4: never a dead address).
    val primary = primaryAddress(addresses)
    val ipPort = addresses?.ipPort.orEmpty()
    val showIpPort = primary != null && addresses?.localName != null && ipPort.isNotEmpty()
    // Issue #79: Wi-Fi off while the server runs — no address is shown at
    // all (any IP would be unreachable from the computer), the card asks
    // for Wi-Fi instead. Derived from the live Addresses model, so the
    // NetworkMonitor → advertiser → watchAddresses flow flips it live.
    val wifiOff = running && addresses?.wifiOff == true
    val fallbackHint =
        if (primary != null && addresses?.localName == null) {
            stringResource(R.string.address_fallback_hint)
        } else {
            null
        }

    var showResetDialog by remember { mutableStateOf(false) }

    if (showResetDialog) {
        ResetIdDialog(
            onConfirm = {
                showResetDialog = false
                onResetId()
            },
            onDismiss = { showResetDialog = false },
        )
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (running) {
                        // Pale green --card-active (owner's «значительно
                        // бледнее» / «салатовый»): #A8D5A2 read as a solid
                        // block, this is the same green at ~75 % toward white.
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
            ),
        border =
            BorderStroke(
                1.dp,
                if (running) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline,
            ),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            StatusLine(status = status, running = running)

            if (wifiOff) {
                WifiOffLine()
            } else if (primary != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Long-press on the address is still a second way to the
                    // «Сбросить ID» dialog (issue #16, kept by #47).
                    Text(
                        text = primary,
                        // 24 sp + one line: the address is always 23 chars and
                        // 28 sp needs 294 dp of the 289 dp available — see the
                        // class KDoc for the measurement.
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        modifier =
                            Modifier.pointerInput(primary) {
                                detectTapGestures(onLongPress = { showResetDialog = true })
                            },
                    )
                    if (showIpPort) {
                        Text(
                            text = ipPort,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (fallbackHint != null) {
                        Text(
                            text = fallbackHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // The action row — visible in *every* state (issue #63, variant
            // A): the server control of the old block 2 moved here, and an
            // address-less `Idle`/`Error` card must still offer «Запустить»/
            // «Повторить» (spec FR-1.4). «Копировать» is gone — the owner
            // removed the button in #63. «Сбросить ID» shows **only while
            // `Running`** (issue #77): outside it there is no address to
            // reset, and alone in the row the control takes the full width.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ServerControlButton(
                    status = status,
                    onStart = onStart,
                    onStop = onStop,
                    onRetry = onRetry,
                    modifier = Modifier.weight(1f),
                )
                if (running) {
                    FlitioButton(
                        text = stringResource(R.string.reset_id_title),
                        style = FlitioButtonStyle.NeutralSoft,
                        icon = Icons.Rounded.Refresh,
                        onClick = { showResetDialog = true },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** The address on the large line: `.local:port` when advertised, else `IP:port`, else nothing. */
private fun primaryAddress(addresses: Addresses?): String? {
    val localTarget = addresses?.localTarget
    if (localTarget != null) return localTarget
    val ipPort = addresses?.ipPort.orEmpty()
    return ipPort.ifEmpty { null }
}

/**
 * Issue #79: the connection card's address slot while Wi-Fi is off — the
 * phone has no address a computer could reach then, so the slot says
 * «Включите Wi-Fi» with the reason underneath (icon + two lines), never an
 * IP. `wifi_off_title` / `wifi_off_hint`, RU + EN in `strings.xml`; no
 * copy/open actions exist for a line that carries no address.
 */
@Composable
private fun WifiOffLine() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.WifiOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.wifi_off_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.wifi_off_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Block 1's status row: a plain round indicator plus the state text —
 * **a bare disc with no glyph in every state** (owner's decision on PR #59
 * review, remark 1: «вообще убрать галочку, оставить только кружок»).
 *
 * The colour alone carries the state: green (`secondary`) while `Running`,
 * grey (`onSurfaceVariant`) otherwise — the mock's «зелёная круглая иконка /
 * когда не активен — индикатор серый». The tick was dropped because it reads
 * as «active/healthy», which is wrong for «Ошибка» and «Остановлен», and is
 * redundant next to the label while `Running`.
 */
@Composable
private fun StatusLine(
    status: ServerStatus,
    running: Boolean,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // The indicator itself: a bare disc, green while `Running`, grey
        // otherwise (PR #59 review, remark 1 — no check in any state).
        Box(
            modifier =
                Modifier
                    .size(20.dp)
                    .background(
                        if (running) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        CircleShape,
                    ),
        )
        Text(
            text = stringResource(statusLabelRes(status)),
            style = MaterialTheme.typography.titleMedium,
            // Errors keep their colour (spec #1); every other state — and
            // `Running`, by #58 answer 2 — is dark text, readable on both the
            // green and the grey card.
            color =
                if (status is ServerStatus.Error) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
        )
    }
}

/**
 * The server-control pill, now **inside the connection card** (issue #63,
 * variant A — the owner's pick over the #58 block-2 layout): «Остановить»
 * while `Running`, «Запустить» while `Idle`, «Повторить» after a failed
 * start. The two transition states show their pending label disabled, so a
 * tap can never race the state machine.
 *
 * `Running` wears [FlitioButtonStyle.DangerSoft] — the pale red of #61 — so
 * the destructive stop reads apart from «Сбросить ID»'s neutral neighbour;
 * every other state wears [FlitioButtonStyle.ProgressSoft] — the pale green
 * with the green label of #77 («Запустить»/«Повторить», the app's start
 * action). The transition labels are disabled, so Material's grey disabled
 * colors show there.
 *
 * «Запустить»/«Повторить» pair two calls (issue #60): the screen first
 * re-requests the FGS session (`ContextCompat.startForegroundService` — after
 * an explicit Stop or an idle-timeout the service is gone), then
 * [com.flitio.ui.MainViewModel.startServer]/[com.flitio.ui.MainViewModel.retryStart]
 * → `ServerLifecycle.start()`, which clears `explicitlyStopped` (manual start
 * of #43). Both calls are idempotent with a live service.
 */
@Composable
private fun ServerControlButton(
    status: ServerStatus,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (labelRes, enabled, action) =
        when (status) {
            is ServerStatus.Running -> Triple(R.string.stop_server, true, onStop)
            is ServerStatus.Error -> Triple(R.string.retry, true, onRetry)
            ServerStatus.Idle -> Triple(R.string.start_server, true, onStart)
            ServerStatus.Starting -> Triple(R.string.stop_server, false, {})
            ServerStatus.Stopping -> Triple(R.string.start_server, false, {})
        }
    FlitioButton(
        text = stringResource(labelRes),
        onClick = action,
        enabled = enabled,
        style = if (status is ServerStatus.Running) FlitioButtonStyle.DangerSoft else FlitioButtonStyle.ProgressSoft,
        icon = Icons.Rounded.PowerSettingsNew,
        modifier = modifier.fillMaxWidth(),
    )
}

/**
 * Status → `strings.xml` key (issue #16 review: errors are mapped **by the
 * typed [ServerErrorCode], never by parsing an exception message** — the
 * string matching that had to be removed from #3 must not come back).
 * `Running` maps to `status_active` («Активен») since the #58 redesign; the
 * FGS notification keeps `server_started` («Flitio работает») as its title —
 * an asymmetry decided in #58 on purpose.
 * Top-level and non-composable so the mapping is unit-testable.
 */
internal fun statusLabelRes(status: ServerStatus): Int =
    when (status) {
        ServerStatus.Idle -> R.string.status_idle
        ServerStatus.Starting -> R.string.status_starting
        is ServerStatus.Running -> R.string.status_active
        ServerStatus.Stopping -> R.string.status_stopping
        is ServerStatus.Error -> errorCodeLabelRes(status.code)
    }

/** Start-failure code → string; see [statusLabelRes]. */
internal fun errorCodeLabelRes(code: ServerErrorCode): Int =
    when (code) {
        ServerErrorCode.PORT_IN_USE -> R.string.error_port_in_use
        ServerErrorCode.ALREADY_RUNNING -> R.string.error_already_running
        ServerErrorCode.UNKNOWN -> R.string.error_unknown
    }

/**
 * «Сбросить ID» confirmation (issue #16). The confirm wears [FlitioButtonStyle.DangerSoft]
 * (issue #61) — pale red, so the destructive action reads apart from the
 * cancel; «Отмена» wears [FlitioButtonStyle.NeutralSoft] (issue #77), the
 * same grey pill as the «Сбросить ID» button that opened this dialog.
 */
@Composable
private fun ResetIdDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Text(
                text = stringResource(R.string.reset_id_title),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.reset_id_message),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            FlitioButton(
                text = stringResource(R.string.reset_id_confirm),
                style = FlitioButtonStyle.DangerSoft,
                onClick = onConfirm,
            )
        },
        dismissButton = {
            FlitioButton(
                text = stringResource(R.string.reset_id_cancel),
                style = FlitioButtonStyle.NeutralSoft,
                onClick = onDismiss,
            )
        },
    )
}
