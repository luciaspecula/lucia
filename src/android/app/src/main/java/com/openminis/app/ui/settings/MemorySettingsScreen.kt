package com.openminis.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.openminis.app.memory.MemorySettings
import kotlinx.coroutines.launch

/**
 * Lucia wave 8.3 — the owner's panel for semantic memory.
 *
 * Every knob that costs tokens is visible and bounded. The header states the
 * worst case in characters, so "how expensive is this" is answered before the
 * switch is flipped, not after the bill.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemorySettingsScreen(
    initial: MemorySettings,
    indexedCount: Int,
    modelAvailable: Boolean,
    onChange: (MemorySettings) -> Unit,
    onBack: () -> Unit,
) {
    var s by remember { mutableStateOf(initial) }
    fun update(n: MemorySettings) { s = n; onChange(n) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Память разговора") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Поиск по смыслу в прошлых разговорах. Найденные фрагменты добавляются в промпт — " +
                    "это токены. Включено с умеренным бюджетом: 6 фрагментов, 3000 символов.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Проиндексировано фрагментов: $indexedCount" +
                    if (modelAvailable) "" else " · модель эмбеддингов не установлена",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()

            Toggle("Включить память", s.enabled) { update(s.copy(enabled = it)) }
            Toggle("Индексировать новые сообщения", s.autoIndex) { update(s.copy(autoIndex = it)) }
            Toggle("Только этот чат", s.currentChatOnly) { update(s.copy(currentChatOnly = it)) }
            Toggle("Помнить и мои ответы", s.indexAssistant) { update(s.copy(indexAssistant = it)) }

            HorizontalDivider()
            ModelSection(modelAvailable)

            HorizontalDivider()
            Text(
                "Худший случай на ход: ~${s.maxChars} символов (≈${s.maxChars / 3} токенов)",
                style = MaterialTheme.typography.labelMedium,
            )
            Slide("Фрагментов за ход: ${s.topK}", s.topK.toFloat(), 1f, 20f) {
                update(s.copy(topK = it.toInt()))
            }
            Slide("Бюджет символов: ${s.maxChars}", s.maxChars.toFloat(), 200f, 8000f) {
                update(s.copy(maxChars = (it / 100).toInt() * 100))
            }
            Slide("Порог близости: ${"%.2f".format(s.minSimilarity)}", s.minSimilarity.toFloat(), 0f, 0.9f) {
                update(s.copy(minSimilarity = it.toDouble()))
            }
            Slide("Вес свежести: ${"%.2f".format(s.recencyWeight)}", s.recencyWeight.toFloat(), 0f, 1f) {
                update(s.copy(recencyWeight = it.toDouble()))
            }
            Slide("Глубина, дней (0 — без предела): ${s.maxAgeDays}", s.maxAgeDays.toFloat(), 0f, 365f) {
                update(s.copy(maxAgeDays = it.toInt()))
            }
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun Slide(label: String, value: Float, from: Float, to: Float, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Slider(value = value, onValueChange = onChange, valueRange = from..to)
    }
}

/**
 * [T-lucia-conv-memory] Model delivery: without an .onnx in filesDir/embeddings
 * the whole memory is an honest no-op, so the panel must offer the one-time
 * download, not just report the absence.
 */
@Composable
private fun ModelSection(initialAvailable: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var available by remember { mutableStateOf(initialAvailable) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Модель эмбеддингов", style = MaterialTheme.typography.labelMedium)
        Text(
            if (available) "Установлена — поиск по смыслу работает."
            else "Не установлена: без неё память молчит. Русская модель rubert-tiny2 (~120 МБ) качается один раз, всё считается на устройстве.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (busy) {
            Text(progress, style = MaterialTheme.typography.labelSmall)
        } else {
            androidx.compose.material3.Button(onClick = {
                busy = true; error = null; progress = "скачиваю…"
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val err = com.openminis.app.embed.EmbeddingModelDownloader.download(ctx) { done, total ->
                        progress = if (total > 0) "%.1f / %.1f МБ".format(done / 1e6, total / 1e6)
                        else "%.1f МБ".format(done / 1e6)
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        busy = false
                        if (err == null) { available = true; progress = "" } else error = err
                    }
                }
            }) { Text(if (available) "Перекачать модель" else "Скачать модель") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
    }
}
