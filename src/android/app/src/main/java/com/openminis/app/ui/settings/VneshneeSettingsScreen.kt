package com.openminis.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.agent.potok.VneshneePlan
import com.openminis.app.agent.potok.VneshneePrefs

/**
 * [E-Vneshnee] Settings › «Внешнее»: настраиваемая «форточка новостей».
 *
 * Тумблер enabled, лимит сигналов в день 1..[VneshneePlan.MAX_LIMIT]
 * (слайдер + степпер) и пополняемый список тем. Всё пишется в
 * [VneshneePrefs] сразу при изменении; сколько реально читать, решает
 * [VneshneePlan.plan] на стороне ритуала — экран только хранит рамку.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VneshneeSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var cfg by remember { mutableStateOf(VneshneePrefs.get(context)) }
    var draft by remember { mutableStateOf("") }

    fun apply(newCfg: VneshneePrefs.Config) {
        cfg = newCfg
        VneshneePrefs.save(context, newCfg)
    }

    fun addTopic() {
        val name = draft.trim()
        if (name.isEmpty()) return
        if (cfg.topics.any { it.equals(name, ignoreCase = true) }) {
            draft = ""
            return
        }
        if (cfg.topics.size >= VneshneePlan.MAX_TOPICS) return
        apply(cfg.copy(topics = cfg.topics + name))
        draft = ""
    }

    SettingsScaffold(
        title = stringResource(R.string.vneshnee_title),
        onBack = onBack,
    ) {
        SettingsSection {
            SettingsSwitchRow(
                title = stringResource(R.string.vneshnee_enabled_title),
                subtitle = stringResource(R.string.vneshnee_enabled_subtitle),
                checked = cfg.enabled,
                onCheckedChange = { apply(cfg.copy(enabled = it)) },
                showDivider = false,
            )
        }

        SettingsSection(
            header = stringResource(R.string.vneshnee_limit_header),
            footer = stringResource(R.string.vneshnee_limit_footer),
        ) {
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.vneshnee_limit_title),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.vneshnee_limit_value, cfg.limitPerDay),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    FilledTonalIconButton(
                        onClick = { apply(cfg.copy(limitPerDay = cfg.limitPerDay - 1)) },
                        enabled = cfg.limitPerDay > VneshneePlan.MIN_LIMIT,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Filled.Remove,
                            contentDescription = stringResource(R.string.vneshnee_limit_dec),
                        )
                    }
                    Text(
                        text = cfg.limitPerDay.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    FilledTonalIconButton(
                        onClick = { apply(cfg.copy(limitPerDay = cfg.limitPerDay + 1)) },
                        enabled = cfg.limitPerDay < VneshneePlan.MAX_LIMIT,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = stringResource(R.string.vneshnee_limit_inc),
                        )
                    }
                }
            }
            var local by remember(cfg.limitPerDay) { mutableStateOf(cfg.limitPerDay.toFloat()) }
            Slider(
                value = local,
                onValueChange = { local = it },
                onValueChangeFinished = {
                    val v = kotlin.math.round(local).toInt()
                        .coerceIn(VneshneePlan.MIN_LIMIT, VneshneePlan.MAX_LIMIT)
                    if (v != cfg.limitPerDay) apply(cfg.copy(limitPerDay = v))
                },
                valueRange = VneshneePlan.MIN_LIMIT.toFloat()..VneshneePlan.MAX_LIMIT.toFloat(),
                steps = VneshneePlan.MAX_LIMIT - VneshneePlan.MIN_LIMIT - 1,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
            )
            VneshneeDivider()
            Text(
                text = stringResource(R.string.vneshnee_anti_doomscroll),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp),
            )
        }

        SettingsSection(
            header = stringResource(R.string.vneshnee_topics_header),
            footer = stringResource(R.string.vneshnee_topics_footer),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, top = 12.dp),
            ) {
                for (topic in cfg.topics) {
                    InputChip(
                        selected = false,
                        onClick = {},
                        enabled = true,
                        label = { Text(topic) },
                        trailingIcon = {
                            IconButton(
                                onClick = { apply(cfg.copy(topics = cfg.topics - topic)) },
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.vneshnee_remove_topic, topic),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        },
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.vneshnee_topic_hint)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { addTopic() }),
                    isError = draft.isNotBlank() &&
                        cfg.topics.any { it.equals(draft.trim(), ignoreCase = true) },
                    supportingText = if (cfg.topics.size >= VneshneePlan.MAX_TOPICS) {
                        { Text(stringResource(R.string.vneshnee_topics_max)) }
                    } else {
                        null
                    },
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = { addTopic() },
                    enabled = draft.isNotBlank() && cfg.topics.size < VneshneePlan.MAX_TOPICS,
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.vneshnee_add),
                    )
                }
            }
        }
    }
}

/** Same hairline SettingsRow draws between rows (no icon → 14dp inset). */
@Composable
private fun VneshneeDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp)
            .height(0.5.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    )
}
