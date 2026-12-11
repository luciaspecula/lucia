package com.openminis.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.data.ErrorArchive
import com.openminis.app.ui.components.MinisTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Сводный архив ошибок — grouped, deduplicated error records from
 * [ErrorArchive] (monthly files under filesDir/errors).
 *
 * Period selector (Today / 7d / 30d / All) + source filter; rows sorted by
 * last occurrence. Tap → detail view with the stack trace in a
 * SelectionContainer and a Copy action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ErrorArchiveScreen(onBack: () -> Unit) {
    // -1 = list, otherwise index into [groups].
    var selectedIndex by remember { mutableIntStateOf(-1) }
    val groups = remember { mutableStateOf<List<ErrorArchive.Group>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var period by remember { mutableIntStateOf(0) }
    var source by remember { mutableStateOf<String?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(period, source, refresh) {
        loading = true
        val since = when (period) {
            0 -> startOfDay()
            1 -> System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)
            2 -> System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)
            else -> 0L
        }
        val src = source
        val loaded = withContext(Dispatchers.IO) {
            runCatching { ErrorArchive.load(since, src) }.getOrDefault(emptyList())
        }
        groups.value = loaded.take(1000)
        loading = false
    }

    if (selectedIndex >= 0 && selectedIndex < groups.value.size) {
        val g = groups.value[selectedIndex]
        ErrorArchiveDetailScreen(
            group = g,
            onBack = { selectedIndex = -1 },
        )
        return
    }

    SettingsScaffold(
        title = stringResource(R.string.errors_title),
        onBack = onBack,
        actions = {
            if (!loading && groups.value.isNotEmpty()) {
                MinisTextButton(onClick = { showClearConfirm = true }) {
                    Text(
                        stringResource(R.string.errors_clear),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        scrollable = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                val labels = listOf(
                    stringResource(R.string.errors_period_today),
                    stringResource(R.string.errors_period_7d),
                    stringResource(R.string.errors_period_30d),
                    stringResource(R.string.errors_period_all),
                )
                labels.forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = period == index,
                        onClick = { period = index },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = labels.size),
                    ) { Text(label) }
                }
            }

            // Source filter chips: All + one per source.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                FilterChip(
                    selected = source == null,
                    onClick = { source = null },
                    label = { Text(stringResource(R.string.errors_filter_all)) },
                )
                Spacer(Modifier.width(8.dp))
                for (s in ErrorArchive.SOURCES) {
                    FilterChip(
                        selected = source == s,
                        onClick = { source = if (source == s) null else s },
                        label = { Text(sourceLabel(s)) },
                    )
                    Spacer(Modifier.width(8.dp))
                }
            }

            Spacer(Modifier.height(8.dp))

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
            } else if (groups.value.isEmpty()) {
                EmptyCard()
            } else {
                groups.value.forEachIndexed { index, g ->
                    ErrorGroupRow(
                        group = g,
                        showDivider = index < groups.value.lastIndex,
                        onClick = { selectedIndex = index },
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.errors_clear_confirm_title)) },
            text = { Text(stringResource(R.string.errors_clear_confirm_text)) },
            confirmButton = {
                MinisTextButton(onClick = {
                    showClearConfirm = false
                    scope.launch {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { ErrorArchive.clear() }
                        }
                        refresh++
                    }
                }) {
                    Text(stringResource(R.string.errors_clear_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                MinisTextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

private fun startOfDay(): Long =
    java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

@Composable
private fun sourceLabel(source: String): String = stringResource(
    when (source) {
        "agent" -> R.string.errors_source_agent
        "network" -> R.string.errors_source_network
        "tts" -> R.string.errors_source_tts
        "scheduled" -> R.string.errors_source_scheduled
        "db" -> R.string.errors_source_db
        "ui" -> R.string.errors_source_ui
        "crash" -> R.string.errors_source_crash
        else -> R.string.errors_source_other
    },
)

@Composable
private fun ErrorGroupRow(group: ErrorArchive.Group, showDivider: Boolean, onClick: () -> Unit) {
    val timeFormat = remember { SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault()) }
    SettingsRow(
        title = shortMessage(group.message),
        subtitle = timeFormat.format(Date(group.lastTs)),
        onClick = onClick,
        showDivider = showDivider,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = sourceLabel(group.source),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme.tertiaryContainer,
                            MaterialTheme.shapes.small,
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
                if (group.count > 1) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.errors_count_times, group.count),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
    )
}

private fun shortMessage(message: String): String =
    message.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

@Composable
private fun EmptyCard() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = stringResource(R.string.errors_empty),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.errors_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ErrorArchiveDetailScreen(group: ErrorArchive.Group, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val timeFormat = remember { SimpleDateFormat("d MMM yyyy HH:mm:ss", Locale.getDefault()) }

    fun copyAll() {
        clipboard.setText(AnnotatedString(errorArchiveDetailText(group)))
        copied = true
    }

    SettingsScaffold(
        title = stringResource(R.string.errors_detail_title),
        onBack = onBack,
        actions = {
            MinisTextButton(onClick = { copyAll() }) {
                Text(stringResource(if (copied) R.string.errors_copied else R.string.common_copy))
            }
        },
    ) {
        Text(
            text = sourceLabel(group.source) + "  ·  " + group.severity +
                if (group.count > 1) "  ·  " + stringResource(R.string.errors_count_times, group.count) else "",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier
                .background(
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.shapes.small,
                )
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.errors_detail_last, timeFormat.format(Date(group.lastTs))),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(R.string.errors_detail_first, timeFormat.format(Date(group.firstTs))),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.errors_detail_message),
            style = MaterialTheme.typography.labelLarge,
        )
        Spacer(Modifier.height(4.dp))
        SelectionContainer {
            Text(
                text = group.message.ifBlank { "—" },
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.errors_detail_stack),
            style = MaterialTheme.typography.labelLarge,
        )
        Spacer(Modifier.height(4.dp))
        val body = group.detail.ifBlank { stringResource(R.string.errors_detail_no_stack) }
        SelectionContainer {
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                ),
                color = if (group.detail.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun errorArchiveDetailText(g: ErrorArchive.Group): String {
    val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    return buildString {
        appendLine("source: ${g.source}  severity: ${g.severity}  count: ${g.count}")
        appendLine("first: ${timeFormat.format(Date(g.firstTs))}")
        appendLine("last:  ${timeFormat.format(Date(g.lastTs))}")
        appendLine("signature: ${g.signature}")
        appendLine()
        appendLine(g.message)
        if (g.detail.isNotBlank()) {
            appendLine()
            appendLine(g.detail)
        }
    }
}
