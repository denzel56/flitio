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
 * Block 1 of the redesign (#58): one **connection card** merging StatusCard + AddressCard — status, `.local:port` large, `IP:port` under it, action row (#63: control + «Сбросить ID», only while `Running`, #77).
 * State colours (#58/#59): `Running` = pale green `--card-active #E9F5E8` (the one new hex) + dark `status_active` (#58 answer 2); address 24 sp one line (#54); long-press → «Сбросить ID» (#47); Wi-Fi off → [WifiOffLine] (#79).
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
            // The action row — visible in *every* state (#63, variant A): the
            // control of the old block 2 moved here, `Idle`/`Error` still offer
            // «Запустить»/«Повторить» (FR-1.4); «Копировать» is gone (#63) and
            // «Сбросить ID» shows only while `Running` (#77 — no address to reset).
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
 * Issue #79: the address slot while Wi-Fi is off — no reachable address exists, so the slot says «Включите Wi-Fi» with the reason
 * (icon + two lines), never an IP; no copy/open actions for a line without an address.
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
 * Block 1's status row: a bare round indicator + state text, **no glyph in any state** (PR #59 review remark 1: «оставить только
 * кружок»). Colour carries the state — green while `Running`, grey otherwise; the tick was dropped as misleading for Error/Stopping.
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
 * The server-control pill inside the card (#63 variant A): «Остановить» while `Running` (DangerSoft #61), «Запустить»/«Повторить»
 * otherwise (ProgressSoft #77), transitions disabled; start/retry re-request the FGS session first, then `lifecycle.start()` (#60/#43).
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
 * Status → `strings.xml` key (#16 review: errors map **by typed [ServerErrorCode], never by parsing a message**); `Running` →
 * `status_active` since #58 (the FGS notification keeps `server_started` — asymmetry decided in #58). Non-composable, unit-testable.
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
 * «Сбросить ID» confirmation (#16): confirm wears [FlitioButtonStyle.DangerSoft] (#61) so the destructive action reads apart from
 * «Отмена» in [FlitioButtonStyle.NeutralSoft] (#77) — the same grey pill that opened the dialog.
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
