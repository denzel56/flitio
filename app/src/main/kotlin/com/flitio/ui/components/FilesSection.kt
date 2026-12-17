package com.flitio.ui.components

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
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
import com.flitio.R
import com.flitio.storage.FileMetadata
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Section title of the screen list — issue #40: «Полученные» / «Received». */
@Composable
internal fun FilesSectionTitle(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.files_received),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    )
}

/**
 * Block 5 of the screen redesign (issue #58): the list becomes **one card** —
 * title on top, the rows (or the empty state) in the middle and the
 * «Последняя активность» footer under a divider at the bottom. The footer used
 * to float below the list in `MainScreen`; per the mock it is part of the card
 * now. Its *value* still comes from `ServerLifecycle` via `MainViewModel` —
 * #41 owns what counts as activity, this only owns where the line is drawn.
 *
 * **Accepted trade-off — PR #59 review, remark 4.** The rows are composed
 * eagerly: `MainScreen` is one `LazyColumn` of five top-level blocks and this
 * card is a *single item* of it, so the rows are not virtualised the way the
 * old `items(files)` were. For the MVP list (dozens of files) the cost is not
 * measurable and the card stays visually whole, so this is accepted on purpose
 * rather than by oversight. **If the list ever grows to hundreds, this is the
 * first place to rework**: a nested `LazyColumn` inside the card would restore
 * virtualisation but needs a height budget (`Modifier.heightIn(max = …)`) that
 * the mock does not define — that is the missing input, not the code.
 *
 * The section is **incoming-only** (issue #40, owner decision): files picked
 * on the phone are seen in the browser (`GET /files` keeps both directions),
 * while this card is labelled «Полученные» — so only `direction == incoming`
 * rows may appear here. The filter lives in
 * [com.flitio.ui.MainViewModel.files]; the HTTP contract is untouched.
 */
@Composable
internal fun FilesCard(
    files: List<FileMetadata>,
    lastActivitySeconds: Int?,
    onOpen: (FileMetadata) -> Unit,
    onHide: (FileMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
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
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FilesSectionTitle()
            if (files.isEmpty()) {
                EmptyFilesState()
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    files.forEach { file ->
                        FileRow(
                            file = file,
                            onOpen = { onOpen(file) },
                            onHide = { onHide(file) },
                        )
                    }
                }
            }
            if (lastActivitySeconds != null) {
                FilesCardFooter(lastActivitySeconds)
            }
        }
    }
}

/**
 * Card footer of issue #58: a hairline divider, then the clock icon and the
 * grey «Последняя активность» line, **centred** (owner's review of PR #59 —
 * this row is not left-aligned). Hidden while there is no server to be active
 * (`null`), so the card never shows a stale "0 sec". The label itself is
 * graded by [lastActivityLabel] (issue #41).
 */
@Composable
private fun FilesCardFooter(
    lastActivitySeconds: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outline,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Schedule,
                // Decorative: the text next to it says the same thing.
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = lastActivityLabel(lastActivitySeconds),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The «Last activity» label with the coarse gradation of issue #41 (variant
 * C): «только что» below 10 s, then seconds, minutes and hours. The value
 * grows smoothly instead of flickering 0↔1 s because only content requests
 * (`/upload`, `/files`, `/files/{id}`) refresh it — a tab polling `GET
 * /status` never does.
 */
@Composable
private fun lastActivityLabel(seconds: Int): String =
    when {
        seconds < 10 -> stringResource(R.string.last_activity_now)
        seconds < 60 -> stringResource(R.string.last_activity, seconds)
        seconds < 3_600 -> stringResource(R.string.last_activity_minutes, seconds / 60)
        else -> stringResource(R.string.last_activity_hours, seconds / 3_600)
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
                // Full path inside Download/flitio/ for folder uploads (issue #44)
                text = if (file.dir.isEmpty()) file.name else "${file.dir}/${file.name}",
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

/**
 * Empty state of the list (issue #16, restyled by #58): the hand-drawn
 * `ic_warning_document` over the bold title and the grey hint, all centred.
 *
 * The illustration is the one icon of the redesign that material-icons does
 * not have — a plain document outline with a folded corner; the mock's rays
 * and then its exclamation badge were dropped on the owner's review («просто
 * иконку файла», «чтобы без кружка») — so it is a vector in `res/drawable`,
 * tinted with the theme's muted colour.
 */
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
        Icon(
            painter = painterResource(R.drawable.ic_warning_document),
            // Decorative: «Нет файлов» below it carries the meaning.
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
