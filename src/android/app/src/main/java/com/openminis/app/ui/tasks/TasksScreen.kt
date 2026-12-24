package com.openminis.app.ui.tasks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.components.MinisAlertDialog
import com.openminis.app.util.MinisHostPaths
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [E-tasks-ui] Экран «Задачи» — трекер Люси: `/var/minis/shared/lyusya/tasks/tasks.json`.
 * Источник правды — CLI `tasks.py`; экран читает и правит те же поля
 * (добавить, сменить статус, удалить) в том же формате файла, а по кнопке
 * «Открыть в чате» отдаёт задачу Люсе новым чатом.
 * Вход — иконка рядом с шедулером на главной.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit = {},
) {
    val context = LocalContext.current
    var raw by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var showDone by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<TaskItem?>(null) }
    val today = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }

    fun reload() {
        raw = runCatching {
            val f = MinisHostPaths.resolve(context.applicationContext, TaskTracker.FILE)
            if (f.isFile) f.readText() else null
        }.getOrNull()
    }

    fun apply(newRaw: String?) {
        if (newRaw == null) return
        runCatching {
            val f = MinisHostPaths.resolve(context.applicationContext, TaskTracker.FILE)
            f.parentFile?.mkdirs()
            f.writeText(newRaw)
        }
        raw = newRaw
    }

    LaunchedEffect(Unit) {
        reload()
        loaded = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tasks_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }, shape = CircleShape) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.tasks_add_title))
            }
        },
    ) { pad ->
        if (!loaded) return@Scaffold
        val all = TaskTracker.parse(raw)
        val active = TaskTracker.sorted(all)
        val done = all.filter { !TaskTracker.isActive(it) }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (active.isEmpty()) {
                item { Text(stringResource(R.string.tasks_empty), style = MaterialTheme.typography.bodyMedium) }
            }
            items(active, key = { it.id }) { t ->
                TaskRow(
                    t = t,
                    today = today,
                    menuOpen = menuFor == t.id,
                    onMenuToggle = { menuFor = if (menuFor == t.id) null else t.id },
                    onMenuDismiss = { menuFor = null },
                    onStatus = { status -> apply(TaskTracker.setStatus(raw, t.id, status, today)); menuFor = null },
                    onOpenChat = { menuFor = null; onOpenChat(TaskTracker.chatPrompt(t)) },
                    onDelete = { menuFor = null; deleteTarget = t },
                )
            }
            if (done.isNotEmpty()) {
                item {
                    TextButton(onClick = { showDone = !showDone }) {
                        Text(
                            if (showDone) {
                                stringResource(R.string.tasks_hide_done)
                            } else {
                                stringResource(R.string.tasks_done_count, done.size)
                            },
                        )
                    }
                }
            }
            if (showDone) {
                items(done, key = { it.id }) { t ->
                    TaskRow(
                        t = t,
                        today = today,
                        menuOpen = menuFor == t.id,
                        onMenuToggle = { menuFor = if (menuFor == t.id) null else t.id },
                        onMenuDismiss = { menuFor = null },
                        onStatus = { status -> apply(TaskTracker.setStatus(raw, t.id, status, today)); menuFor = null },
                        onOpenChat = { menuFor = null; onOpenChat(TaskTracker.chatPrompt(t)) },
                        onDelete = { menuFor = null; deleteTarget = t },
                    )
                }
            }
        }
    }

    if (showAdd) {
        AddTaskDialog(
            onDismiss = { showAdd = false },
            onAdd = { title, prio, due, tags, note ->
                val newRaw = TaskTracker.add(raw, title, prio, due, tags, note, today)
                if (newRaw != null) {
                    apply(newRaw)
                    showAdd = false
                }
                newRaw != null
            },
        )
    }

    deleteTarget?.let { t ->
        MinisAlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = stringResource(R.string.tasks_delete_title),
            text = stringResource(R.string.tasks_delete_message, t.title),
            confirmText = stringResource(R.string.tasks_delete),
            isDestructive = true,
            onConfirm = {
                apply(TaskTracker.remove(raw, t.id))
                deleteTarget = null
            },
        )
    }
}

@Composable
private fun TaskRow(
    t: TaskItem,
    today: String,
    menuOpen: Boolean,
    onMenuToggle: () -> Unit,
    onMenuDismiss: () -> Unit,
    onStatus: (String) -> Unit,
    onOpenChat: () -> Unit,
    onDelete: () -> Unit,
) {
    val overdue = TaskTracker.isOverdue(t, today)
    Box {
        Column(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onMenuToggle).padding(vertical = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "P%d".format(Locale.US, t.prio),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (t.prio == 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    TaskTracker.statusMark(t.status) + " " + t.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (t.due.isNotBlank()) {
                    Text(
                        t.due,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            if (t.tags.isNotEmpty()) {
                Text(
                    t.tags.joinToString(" ") { "#$it" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (t.note.isNotBlank()) {
                Text(
                    t.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = onMenuDismiss) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.tasks_open_chat)) },
                leadingIcon = { Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null) },
                onClick = onOpenChat,
            )
            HorizontalDivider()
            TaskTracker.STATUSES.forEach { status ->
                DropdownMenuItem(
                    text = { Text(TaskTracker.statusMark(status) + " " + statusLabel(status)) },
                    onClick = { onStatus(status) },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(R.string.tasks_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                onClick = onDelete,
            )
        }
    }
}

@Composable
private fun statusLabel(status: String): String = stringResource(
    when (status) {
        "doing" -> R.string.tasks_status_doing
        "waiting" -> R.string.tasks_status_waiting
        "done" -> R.string.tasks_status_done
        "dropped" -> R.string.tasks_status_dropped
        else -> R.string.tasks_status_backlog
    },
)

@Composable
private fun AddTaskDialog(
    onDismiss: () -> Unit,
    onAdd: (String, Int, String, List<String>, String) -> Boolean,
) {
    var title by remember { mutableStateOf("") }
    var prio by remember { mutableStateOf(2) }
    var due by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tasks_add_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.tasks_field_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 3).forEach { p ->
                        FilterChip(
                            selected = prio == p,
                            onClick = { prio = p },
                            label = { Text("P$p") },
                        )
                    }
                }
                OutlinedTextField(
                    value = due,
                    onValueChange = { due = it },
                    label = { Text(stringResource(R.string.tasks_field_due)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text(stringResource(R.string.tasks_field_tags)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.tasks_field_note)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = {
                    val list = tags.split(",", ";")
                        .map { it.trim().removePrefix("#").trim() }
                        .filter { it.isNotEmpty() }
                    onAdd(title, prio, due, list, note)
                },
            ) { Text(stringResource(R.string.tasks_add_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
