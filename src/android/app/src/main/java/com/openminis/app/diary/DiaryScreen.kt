package com.openminis.app.diary

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsScaffold
import com.openminis.app.ui.settings.SettingsSection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The diary screen. Quiet on purpose: no badges, no unread counters, no
 * "new" markers. It is a room you enter, not a feed that pushes.
 *
 * Restyled to the shared settings language: SettingsScaffold + grouped
 * SettingsSection cards, filter chips on one horizontally scrollable row,
 * entries as inset rows with dividers (same rhythm as MemoryManagementScreen).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiaryScreen(
    entries: List<DiaryStore.Entry>,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    filter: DiaryStore.Kind? = null,
    onFilter: (DiaryStore.Kind?) -> Unit = {},
    onAutofill: (() -> Int)? = null,
) {
    var selected by remember { mutableStateOf(filter) }
    var autofillMsg by remember { mutableStateOf<String?>(null) }
    val autofillAddedFmt = stringResource(R.string.diary_autofill_added)
    val autofillNoneMsg = stringResource(R.string.diary_autofill_none)
    SettingsScaffold(
        title = stringResource(R.string.settings_diary),
        onBack = onBack,
        actions = {
            if (onAutofill != null) {
                TextButton(onClick = {
                    val n = onAutofill()
                    autofillMsg = if (n > 0) autofillAddedFmt.format(n) else autofillNoneMsg
                }) {
                    Text(
                        stringResource(R.string.diary_autofill),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        },
        scrollable = false,
    ) {
        // Filters: one row of chips, horizontally scrollable — nothing wraps.
        SettingsSection(
            header = stringResource(R.string.diary_filter_header),
            footer = autofillMsg,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = selected == null,
                    onClick = { selected = null; onFilter(null) },
                    label = { Text(stringResource(R.string.diary_filter_all)) },
                )
                DiaryStore.Kind.entries.forEach { k ->
                    FilterChip(
                        selected = selected == k,
                        onClick = { selected = k; onFilter(k) },
                        label = { Text(k.label) },
                    )
                }
            }
        }
        if (entries.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                SettingsSection {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            stringResource(R.string.diary_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.diary_empty_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                item {
                    SettingsSection(header = stringResource(R.string.diary_section_entries)) {
                        entries.forEachIndexed { index, e ->
                            DiaryEntryRow(entry = e, onClick = { onOpen(e.id) })
                            if (index < entries.size - 1) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
                item { Spacer(modifier = Modifier.height(24.dp)) }
            }
        }
    }
}

/** One diary entry as a settings-style row: kind mark, title, muted mono date, body preview, source tag. */
@Composable
private fun DiaryEntryRow(entry: DiaryStore.Entry, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .background(
                    MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(8.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                entry.kind.mark,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.title.ifBlank { entry.body.take(60) },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    STAMP.format(Date(entry.ts)),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
            if (entry.body.isNotBlank()) {
                Text(
                    entry.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            entry.source?.let { src ->
                Text(
                    src,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val STAMP = SimpleDateFormat("dd.MM HH:mm", Locale.US)