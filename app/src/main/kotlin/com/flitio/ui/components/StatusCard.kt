package com.flitio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flitio.R
import com.flitio.server.ServerErrorCode
import com.flitio.server.ServerStatus

/**
 * StatusCard of spec #1: «● работает / [Стоп]», plus the `Error` + «Повторить»
 * of FR-1.4 (issue #16).
 *
 * The dot follows the page's `.pill`: green while the server answers, red on a
 * start failure, muted otherwise — one dot, no new colours.
 *
 * Issue #38: the status line and the button are **stacked vertically, both
 * centred** — the horizontal Row crowded narrow phone screens. The dot stays
 * on the same line as the status text; on wide screens the same vertical
 * layout keeps working (a responsive Row was optional in the issue, and the
 * app has no window-size infrastructure to switch on).
 */
@Composable
internal fun StatusCard(
    status: ServerStatus,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isError = status is ServerStatus.Error
    val dotColor =
        when (status) {
            is ServerStatus.Running -> MaterialTheme.colorScheme.secondary
            is ServerStatus.Error -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    Card(
        modifier = modifier.fillMaxWidth(),
        // `.card`: 20 dp radius, white surface, 1 px border, no elevation.
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // One line: dot + status, the whole line centred in the card.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(10.dp)
                            .background(dotColor, CircleShape),
                )
                Text(
                    text = stringResource(statusLabelRes(status)),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    // A long status wraps to centred lines instead of pushing
                    // the card sideways (issue #38).
                    textAlign = TextAlign.Center,
                )
            }
            when (status) {
                is ServerStatus.Running -> FlitioButton(text = stringResource(R.string.stop_server), onClick = onStop)
                is ServerStatus.Error -> FlitioButton(text = stringResource(R.string.retry), onClick = onRetry)
                else -> Unit
            }
        }
    }
}

/**
 * Status → `strings.xml` key (issue #16 review: errors are mapped **by the
 * typed [ServerErrorCode], never by parsing an exception message** — the
 * string matching that had to be removed from #3 must not come back).
 * Top-level and non-composable so the mapping is unit-testable.
 */
internal fun statusLabelRes(status: ServerStatus): Int =
    when (status) {
        ServerStatus.Idle -> R.string.status_idle
        ServerStatus.Starting -> R.string.status_starting
        is ServerStatus.Running -> R.string.server_started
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
