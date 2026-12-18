package com.openminis.app.ui.settings

import android.content.Context

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.agent.potok.CmfDecision
import com.openminis.app.agent.potok.CmfModelDownloader
import com.openminis.app.agent.potok.PotokHeart
import com.openminis.app.agent.potok.PotokInitiative
import com.openminis.app.agent.potok.PotokPrefs
import com.openminis.app.util.MinisHostPaths
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * [E-PotokSettings] Settings › Personality › "Поток": the ten numbers of
 * [com.openminis.app.agent.potok.PotokHeart] (five base drives + five decay
 * time constants), three presets, and the initiative ritual switch.
 *
 * Presets and sliders write [PotokPrefs.Config] in one go; the heart picks the
 * new values up on its next tick (the cache is dropped on save). The ritual
 * switch and interval go through [PotokInitiative.configureRitual], which also
 * mirrors them onto the scheduled task "Инициатива Люси (Поток)".
 */
@Composable
fun PotokSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var cfg by remember { mutableStateOf(PotokPrefs.get(context)) }
    // [T-potok-screen-live] Живой снимок влечений: крутишь ручку — сразу видно,
    // где окажется канал. Обновляем раз в две секунды, пока экран открыт.
    val heart = remember { PotokHeart(context) }
    var live by remember { mutableStateOf(snapshotMap(heart)) }
    // [T-potok-journal-screen] Последние 20 строк журнала решений — читаем файл
    // из minis-global (можно и из песочницы). Обновляем раз в 5 с, пока экран открыт.
    var journal by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(Unit) {
        while (true) {
            live = snapshotMap(heart)
            journal = withContext(Dispatchers.IO) { readJournalTail(context, 20) }
            delay(2_000L)
        }
    }
    var ritualOn by remember { mutableStateOf(PotokInitiative.isEnabled(context)) }
    var intervalMin by remember { mutableStateOf(PotokInitiative.intervalMin(context)) }

    fun apply(newCfg: PotokPrefs.Config) {
        cfg = newCfg
        PotokPrefs.save(context, newCfg)
    }

    SettingsScaffold(
        title = stringResource(R.string.potok_title),
        onBack = onBack,
        actions = {
            if (!cfg.isDefault()) {
                Text(
                    text = stringResource(R.string.potok_reset),
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .clickable { apply(PotokPrefs.Config()) },
                )
            }
        },
    ) {
        SettingsSection(
            header = stringResource(R.string.potok_presets_header),
            footer = stringResource(R.string.potok_presets_footer),
        ) {
            PotokPresetRow(cfg = cfg, onPick = ::apply)
        }

        SettingsSection(
            header = stringResource(R.string.potok_live_header),
            footer = stringResource(R.string.potok_live_footer),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                for (row in listOf(
                    PotokHeart.Channel.CURIOSITY to R.string.potok_base_curiosity,
                    PotokHeart.Channel.SOCIAL to R.string.potok_base_social,
                    PotokHeart.Channel.UNFINISHED to R.string.potok_base_unfinished,
                    PotokHeart.Channel.ANXIETY to R.string.potok_base_anxiety,
                )) {
                    LiveRow(
                        label = stringResource(row.second),
                        value = live[row.first.name.lowercase()] ?: 0.0,
                        trip = heart.tripOf(row.first),
                    )
                }
                val fatigue = live["fatigue"] ?: 0.0
                Text(
                    text = stringResource(
                        R.string.potok_live_fatigue,
                        fmt(fatigue),
                        fmt(heart.fatigueVetoLevel),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        SettingsSection(header = stringResource(R.string.potok_advanced_header)) {
            PotokSlider(
                title = stringResource(R.string.potok_base_curiosity),
                description = stringResource(R.string.potok_base_curiosity_desc),
                status = tripStatus(PotokHeart.Channel.CURIOSITY, live["curiosity"] ?: 0.0, heart),
                value = cfg.baseCuriosity,
                range = 0.0..PotokPrefs.MAX_BASE_CURIOSITY,
                onChange = { apply(cfg.copy(baseCuriosity = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_base_anxiety),
                description = stringResource(R.string.potok_base_anxiety_desc),
                status = tripStatus(PotokHeart.Channel.ANXIETY, live["anxiety"] ?: 0.0, heart),
                value = cfg.baseAnxiety,
                range = 0.0..1.0,
                onChange = { apply(cfg.copy(baseAnxiety = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_base_social),
                description = stringResource(R.string.potok_base_social_desc),
                status = tripStatus(PotokHeart.Channel.SOCIAL, live["social"] ?: 0.0, heart),
                value = cfg.baseSocial,
                range = 0.0..1.0,
                onChange = { apply(cfg.copy(baseSocial = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_base_unfinished),
                description = stringResource(R.string.potok_base_unfinished_desc),
                status = tripStatus(PotokHeart.Channel.UNFINISHED, live["unfinished"] ?: 0.0, heart),
                value = cfg.baseUnfinished,
                range = 0.0..1.0,
                onChange = { apply(cfg.copy(baseUnfinished = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_base_fatigue),
                description = stringResource(R.string.potok_base_fatigue_desc),
                value = cfg.baseFatigue,
                range = 0.0..PotokPrefs.MAX_BASE_FATIGUE,
                onChange = { apply(cfg.copy(baseFatigue = it)) },
                showDivider = false,
            )
        }

        SettingsSection(
            header = stringResource(R.string.potok_decay_header),
            footer = stringResource(R.string.potok_decay_footer),
        ) {
            PotokSlider(
                title = stringResource(R.string.potok_tau_curiosity),
                description = stringResource(R.string.potok_tau_curiosity_desc),
                value = cfg.tauCuriosity,
                range = PotokPrefs.MIN_TAU..PotokPrefs.MAX_TAU,
                hours = true,
                onChange = { apply(cfg.copy(tauCuriosity = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_tau_anxiety),
                description = stringResource(R.string.potok_tau_anxiety_desc),
                value = cfg.tauAnxiety,
                range = PotokPrefs.MIN_TAU..PotokPrefs.MAX_TAU,
                hours = true,
                onChange = { apply(cfg.copy(tauAnxiety = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_tau_social),
                description = stringResource(R.string.potok_tau_social_desc),
                value = cfg.tauSocial,
                range = PotokPrefs.MIN_TAU..PotokPrefs.MAX_TAU,
                hours = true,
                onChange = { apply(cfg.copy(tauSocial = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_tau_unfinished),
                description = stringResource(R.string.potok_tau_unfinished_desc),
                value = cfg.tauUnfinished,
                range = PotokPrefs.MIN_TAU..PotokPrefs.MAX_TAU,
                hours = true,
                onChange = { apply(cfg.copy(tauUnfinished = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_tau_fatigue),
                description = stringResource(R.string.potok_tau_fatigue_desc),
                value = cfg.tauFatigue,
                range = 0.0..PotokPrefs.MAX_TAU,
                hours = true,
                allowInstant = true,
                onChange = { apply(cfg.copy(tauFatigue = it)) },
                showDivider = false,
            )
        }

        SettingsSection(
            header = stringResource(R.string.potok_ritual_header),
            footer = stringResource(R.string.potok_ritual_footer),
        ) {
            SettingsSwitchRow(
                title = stringResource(R.string.potok_ritual_title),
                subtitle = stringResource(R.string.potok_ritual_subtitle),
                checked = ritualOn,
                enabled = true,
                onCheckedChange = { on ->
                    ritualOn = on
                    PotokInitiative.configureRitual(context, on, intervalMin)
                },
            )
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(
                    text = stringResource(R.string.potok_ritual_interval),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.potok_ritual_interval_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.padding(top = 6.dp))
                Row {
                    for (min in PotokInitiative.INTERVAL_CHOICES_MIN) {
                        FilterChip(
                            selected = intervalMin == min,
                            onClick = {
                                intervalMin = min
                                PotokInitiative.configureRitual(context, ritualOn, min)
                            },
                            label = { Text(stringResource(R.string.potok_ritual_min, min)) },
                            enabled = ritualOn,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                    }
                }
            }
        }

        PotokCmfSection()

        SettingsSection(
            header = stringResource(R.string.potok_journal_header),
            footer = stringResource(R.string.potok_journal_footer),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                if (journal.isEmpty()) {
                    Text(
                        text = stringResource(R.string.potok_journal_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    for (line in journal) {
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/** [T-potok-cmf] System One v1: бинарник cortiq (в APK) и модель CMF (загрузка по кнопке). */
@Composable
private fun PotokCmfSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var modelOk by remember {
        mutableStateOf(CmfDecision.modelFile(context).let { it.exists() && it.length() == CmfModelDownloader.MODEL_BYTES })
    }
    var modelOld by remember {
        mutableStateOf(CmfDecision.modelFile(context).let { it.exists() && it.length() != CmfModelDownloader.MODEL_BYTES })
    }
    var busy by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(0L) }
    var total by remember { mutableStateOf(0L) }
    var err by remember { mutableStateOf<String?>(null) }
    SettingsSection(
        header = stringResource(R.string.potok_cmf_header),
        footer = stringResource(R.string.potok_cmf_footer),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = stringResource(
                    if (CmfDecision.binary(context) != null) R.string.potok_cmf_binary_ok
                    else R.string.potok_cmf_binary_missing,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (modelOk) {
                Text(
                    text = stringResource(R.string.potok_cmf_model_ok),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.potok_cmf_test),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        testResult = "…"
                        scope.launch {
                            testResult = withContext(Dispatchers.IO) {
                                // Встроенный в модель навык banking77 — проверка
                                // «бинарник + модель + JVM-обёртка» без своего навыка.
                                val v = CmfDecision.decide(
                                    context, "banking77", "I still have not received my new card",
                                )
                                if (v == null) "нет ответа (бинарник или модель не отработали)"
                                else String.format(Locale.US, "%s · confidence %.2f · %s", v.label, v.confidence, v.action)
                            }
                        }
                    },
                )
                testResult?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (busy) {
                val pct = if (total > 0) (done * 100 / total) else 0
                Text(
                    text = stringResource(R.string.potok_cmf_downloading, pct.toInt(), (done / 1048576).toInt(), (total / 1048576).toInt()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                if (modelOld) {
                    Text(
                        text = stringResource(R.string.potok_cmf_model_outdated),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    text = stringResource(R.string.potok_cmf_download),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable {
                        busy = true
                        err = null
                        scope.launch {
                            val e = withContext(Dispatchers.IO) {
                                CmfModelDownloader.download(
                                    context,
                                    onProgress = { d, tt -> done = d; total = tt },
                                )
                            }
                            busy = false
                            if (e == null) { modelOk = true; modelOld = false } else err = e
                        }
                    },
                )
            }
            err?.let { saved ->
                Text(
                    text = saved,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** One chip per preset; the chip is selected while the config equals it exactly. */
@Composable
private fun PotokPresetRow(cfg: PotokPrefs.Config, onPick: (PotokPrefs.Config) -> Unit) {
    val presets = listOf(
        Triple(R.string.potok_preset_calm, POTOK_PRESET_CALM, R.string.potok_preset_calm_desc),
        Triple(R.string.potok_preset_curious, PotokPrefs.Config(), R.string.potok_preset_curious_desc),
        Triple(R.string.potok_preset_social, POTOK_PRESET_SOCIAL, R.string.potok_preset_social_desc),
    )
    Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            for ((titleRes, preset, _) in presets) {
                FilterChip(
                    selected = cfg == preset,
                    onClick = { onPick(preset) },
                    label = { Text(stringResource(titleRes)) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
        for ((_, preset, descRes) in presets) {
            if (cfg == preset) {
                Text(
                    text = stringResource(descRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** Снимок влечений в виде простой карты — Compose не любит JSONObject как state. */
private fun snapshotMap(heart: PotokHeart): Map<String, Double> {
    val json = heart.snapshot()
    return listOf("curiosity", "anxiety", "social", "unfinished", "fatigue")
        .associateWith { json.optDouble(it, 0.0) }
}

private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)

/** Строка под слайдером: где канал сейчас и сколько ему до порога. */
@Composable
private fun tripStatus(channel: PotokHeart.Channel, current: Double, heart: PotokHeart): String {
    val trip = heart.tripOf(channel)
    return if (current >= trip) {
        stringResource(R.string.potok_status_fired, fmt(current), fmt(trip))
    } else {
        stringResource(R.string.potok_status_below, fmt(current), fmt(trip), fmt(trip - current))
    }
}

/** Одна строка живого снимка: название, значение, порог. */
@Composable
private fun LiveRow(label: String, value: Double, trip: Double) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = fmt(value),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (value >= trip) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = " / ${fmt(trip)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A titled slider with a "what it does" line. The value is written when the
 * drag ends, so a sweep across the range is one prefs write, not fifty.
 */
@Composable
private fun PotokSlider(
    title: String,
    description: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    onChange: (Double) -> Unit,
    status: String? = null,
    hours: Boolean = false,
    allowInstant: Boolean = false,
    showDivider: Boolean = true,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = sliderLabel(value, hours, allowInstant),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (status != null) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        var local by remember(value) { mutableStateOf(value.toFloat()) }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onChange(round(local.toDouble(), range)) },
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp),
        )
        if (showDivider) SettingsDivider()
    }
}

/** Same hairline SettingsRow draws between rows (no icon → 14dp inset). */
@Composable
private fun SettingsDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp)
            .height(0.5.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    )
}

private fun round(v: Double, range: ClosedFloatingPointRange<Double>): Double =
    v.coerceIn(range.start, range.endInclusive).let {
        Math.round(it * 100) / 100.0
    }

private fun sliderLabel(value: Double, hours: Boolean, allowInstant: Boolean): String {
    val n = String.format(Locale.US, "%.2f", value)
    return when {
        hours && allowInstant && value <= 0.0 -> "0"
        hours -> "$n h"
        else -> n
    }
}

/** Calm: fewer impulses, slower, more tired — she speaks first rarely. */
private val POTOK_PRESET_CALM = PotokPrefs.Config(
    baseCuriosity = 0.24,
    baseAnxiety = 0.08,
    baseSocial = 0.50,
    baseUnfinished = 0.06,
    baseFatigue = 0.24,
    tauCuriosity = 5.0,
    tauAnxiety = 3.0,
    tauSocial = 8.0,
    tauUnfinished = 6.0,
    tauFatigue = 1.5,
)

/** Social: she misses the owner sooner and the wish to be near fades slowly. */
private val POTOK_PRESET_SOCIAL = PotokPrefs.Config(
    baseCuriosity = 0.36,
    baseAnxiety = 0.12,
    baseSocial = 0.60,
    baseUnfinished = 0.10,
    baseFatigue = 0.08,
    tauCuriosity = 3.0,
    tauAnxiety = 1.5,
    tauSocial = 2.0,
    tauUnfinished = 4.0,
    tauFatigue = 0.0,
)


/**
 * [T-potok-journal-screen] Последние [limit] строк журнала решений из
 * minis-global/shared/lyusya/potok/journal-*.jsonl, по-человечески.
 * Читает два последних файла (вчера и сегодня), чтобы утро не было пустым.
 */
private fun readJournalTail(context: Context, limit: Int): List<String> {
    val dir = MinisHostPaths.resolve(context, "/var/minis/shared/lyusya/potok")
    val files = dir.listFiles { f -> f.isFile && f.name.startsWith("journal-") && f.name.endsWith(".jsonl") }
        ?.sortedBy { it.name } ?: return emptyList()
    val lines = ArrayList<String>()
    for (f in files.takeLast(2)) {
        runCatching { f.useLines { seq -> seq.forEach { if (it.isNotBlank()) lines.add(it) } } }
    }
    return lines.takeLast(limit).map { formatJournalLine(it) }
}

/** Одна строка JSONL → «09:41  message  p=0.61  social:calm». */
internal fun formatJournalLine(raw: String): String = runCatching {
    val o = JSONObject(raw)
    val ms = o.optLong("ts", 0L) * 1000L
    val time = java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(ms))
    val p = if (o.isNull("p")) "—" else String.format(Locale.US, "%.2f", o.optDouble("p", 0.0))
    val action = o.optString("action", "?")
    val limit = o.optString("limit", "none")
    val out = o.optString("out", "-")
    val tail = when {
        limit != "none" -> "  · $limit"
        out != "-" -> "  · $out"
        else -> ""
    }
    "$time  $action  p=$p$tail"
}.getOrElse { raw.take(80) }
