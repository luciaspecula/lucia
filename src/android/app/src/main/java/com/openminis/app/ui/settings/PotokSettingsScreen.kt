package com.openminis.app.ui.settings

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.agent.potok.PotokInitiative
import com.openminis.app.agent.potok.PotokPrefs
import java.util.Locale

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

        SettingsSection(header = stringResource(R.string.potok_advanced_header)) {
            PotokSlider(
                title = stringResource(R.string.potok_base_curiosity),
                description = stringResource(R.string.potok_base_curiosity_desc),
                value = cfg.baseCuriosity,
                range = 0.0..PotokPrefs.MAX_BASE_CURIOSITY,
                onChange = { apply(cfg.copy(baseCuriosity = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_base_anxiety),
                description = stringResource(R.string.potok_base_anxiety_desc),
                value = cfg.baseAnxiety,
                range = 0.0..1.0,
                onChange = { apply(cfg.copy(baseAnxiety = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_base_social),
                description = stringResource(R.string.potok_base_social_desc),
                value = cfg.baseSocial,
                range = 0.0..1.0,
                onChange = { apply(cfg.copy(baseSocial = it)) },
            )
            PotokSlider(
                title = stringResource(R.string.potok_base_unfinished),
                description = stringResource(R.string.potok_base_unfinished_desc),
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
