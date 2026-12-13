package com.dconnect.ui.components

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dconnect.R
import com.dconnect.network.Addresses
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long the copy button shows its «Copied» label — same as the page (1.5 s). */
private const val COPIED_LABEL_MILLIS = 1_500L

/**
 * AddressCard of spec #1 (issue #16): `.local` **large**, `IP:port` on the
 * second line, [Копировать] (accent — one of the two blue buttons) and
 * [Открыть] (`ACTION_VIEW`), long-press → «Сбросить ID» with a confirmation.
 *
 * Issue #16 API requirements, enforced here:
 * - `.local` is shown only while `mdnsRegistered` (FR-1.2 / FR-2.3) — an
 *   unregistered name would be an address the user cannot open;
 * - the copy/open target is never the bind address `0.0.0.0` and never empty:
 *   both buttons are disabled when there is nothing that works;
 * - when mDNS is unavailable the card falls back to `IP:port` **with an
 *   explanation** (FR-1.2), not to a bare address.
 */
@Composable
internal fun AddressCard(
    addresses: Addresses,
    onResetId: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val localName = addresses.localName
    val ipPort = addresses.ipPort
    // `.local` large first, `IP:port` below it; without mDNS the IP takes the
    // large line and the hint explains why there is no `.local`.
    val primary = localName ?: ipPort
    if (primary.isEmpty()) return

    val target = addresses.localTarget ?: ipPort
    val url = if (target.isEmpty()) null else "http://$target"

    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    val fallbackHint = if (localName == null) stringResource(R.string.address_fallback_hint) else null

    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_LABEL_MILLIS)
            copied = false
        }
    }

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
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.address_label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            // Long-press on the address opens «Сбросить ID» (issue #16).
            Text(
                text = primary,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    Modifier.pointerInput(primary) {
                        detectTapGestures(onLongPress = { showResetDialog = true })
                    },
            )
            if (ipPort.isNotEmpty() && localName != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = ipPort,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (fallbackHint != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = fallbackHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DconnectButton(
                    text = stringResource(if (copied) R.string.address_copied else R.string.copy_address),
                    style = DconnectButtonStyle.Accent,
                    enabled = url != null,
                    onClick = {
                        val address = url ?: return@DconnectButton
                        // Clipboard has only the suspend setClipEntry (compose-ui
                        // 1.8+): text goes in as a ClipData converted to ClipEntry.
                        scope.launch { clipboard.setClipEntry(ClipData.newPlainText(null, address).toClipEntry()) }
                        copied = true
                    },
                )
                DconnectButton(
                    text = stringResource(R.string.open_in_browser),
                    enabled = url != null,
                    onClick = {
                        val address = url ?: return@DconnectButton
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)))
                        }
                    },
                )
            }
        }
    }
}

/**
 * «Сбросить ID» confirmation (issue #16). Buttons are neutral on purpose: the
 * spec keeps blue for download/copy only, and a destructive confirm must not
 * wear the accent.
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
            DconnectButton(text = stringResource(R.string.reset_id_confirm), onClick = onConfirm)
        },
        dismissButton = {
            DconnectButton(text = stringResource(R.string.reset_id_cancel), onClick = onDismiss)
        },
    )
}
