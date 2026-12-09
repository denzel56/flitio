package com.dconnect.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dconnect.R
import com.dconnect.storage.FileMetadata
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Section title of the screen list — issue #16: «На телефоне». */
@Composable
internal fun FilesSectionTitle(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.files_on_phone),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    )
}

/**
 * One row of the list (`.row` of `styles.css`): name on top, size · date and
 * the actions below — [▸] open and [✕] hide, the two actions issue #16 gives
 * the phone list (there is deliberately **no download button**: transfer is
 * driven from the browser on the PC, owner decision for #16).
 */
@Composable
internal fun FileRow(
    file: FileMetadata,
    onOpen: () -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val units = stringArrayResource(R.array.size_units).toList()
    val meta = remember(file, units) { fileMeta(file, units) }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium, // `.row`: 16 dp radius
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = file.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onOpen) {
                    Icon(
                        painter = painterResource(R.drawable.ic_open_in_new),
                        contentDescription = stringResource(R.string.file_open),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = onHide) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.file_hide),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** Empty state with the drag & drop hint (issue #16). */
@Composable
internal fun EmptyFilesState(modifier: Modifier = Modifier) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.no_files),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.no_files_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** `size · date` — the same wording the browser row shows (issue #6). */
private fun fileMeta(
    file: FileMetadata,
    units: List<String>,
): String =
    buildList {
        if (file.size >= 0) add(formatSize(file.size, units))
        // Legacy records store 0 — the page skips the date for them too.
        if (file.createdAt > 0) add(formatDateTime(file.createdAt))
    }.joinToString(" · ")

/**
 * Bytes → "1.5 MB" / "1,5 МБ" with binary (1024) steps — a port of
 * `formatSize` from `assets/js/format.js`, including the unit words of the
 * i18n dictionary (`R.array.size_units`, RU + EN).
 */
internal fun formatSize(
    byteCount: Long,
    units: List<String>,
): String {
    if (byteCount < 0 || units.isEmpty()) return ""
    var value = byteCount.toDouble()
    var unitIndex = 0
    while (value >= 1024 && unitIndex < units.size - 1) {
        value /= 1024
        unitIndex += 1
    }
    if (unitIndex == 0) return "${Math.round(value)} ${units[0]}"
    val digits = if (value < 10) 1 else 0
    val rounded = String.format(Locale.getDefault(), "%.${digits}f", value).removeSuffix(".0")
    return "$rounded ${units[unitIndex]}"
}

/** Epoch millis → the locale's short date+time; empty string when unparsable. */
internal fun formatDateTime(epochMillis: Long): String =
    try {
        DateFormat
            .getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(epochMillis))
    } catch (e: Exception) {
        ""
    }
