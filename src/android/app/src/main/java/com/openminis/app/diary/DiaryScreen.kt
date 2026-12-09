package com.openminis.app.diary

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The diary screen. Quiet on purpose: no badges, no unread counters, no
 * "new" markers. It is a room you enter, not a feed that pushes.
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
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Дневник") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
                actions = {
                    if (onAutofill != null) {
                        TextButton(onClick = {
                            val n = onAutofill()
                            autofillMsg = if (n > 0) "Добавлено из хроник: $n" else "Новых записей в хрониках нет"
                        }) {
                            Text("из хроник", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(onClick = { selected = null; onFilter(null) }) {
                    Text("всё", style = MaterialTheme.typography.labelMedium)
                }
                DiaryStore.Kind.entries.forEach { k ->
                    TextButton(onClick = { selected = k; onFilter(k) }) {
                        Text(k.label, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            autofillMsg?.let { msg ->
                Text(
                    msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            HorizontalDivider()
            if (entries.isEmpty()) {
                Text(
                    "Пока пусто. Здесь появятся сны, замеченное в мире и решения промолчать.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(entries, key = { it.id }) { e ->
                        Column(
                            Modifier.fillMaxWidth().clickable { onOpen(e.id) }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(e.kind.mark, style = MaterialTheme.typography.labelMedium)
                                Text(
                                    STAMP.format(Date(e.ts)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                )
                            }
                            Text(
                                e.title.ifBlank { e.body.take(60) },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }
        }
    }
}

private val STAMP = SimpleDateFormat("dd.MM HH:mm", Locale.US)
