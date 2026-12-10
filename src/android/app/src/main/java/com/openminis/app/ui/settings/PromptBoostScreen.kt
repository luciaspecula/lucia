package com.openminis.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.agent.PromptBoost
import com.openminis.app.agent.PromptBoostStore
import com.openminis.app.ui.components.MinisButton
import com.openminis.app.ui.components.SectionTextField

/**
 * [T-frontier-boost] Settings › Prompt boost — view / hand-edit the boost
 * artifact served to models whose promptMode is "boost".
 *
 *  - The text field shows the stored artifact (or a fresh boost of the last
 *    captured base when nothing is stored yet).
 *  - Saving a hand edit pins the artifact (manual_override = true) and pauses
 *    auto-regeneration until "Regenerate" clears the pin.
 *  - "Regenerate" rebuilds from the last base captured by buildSystemPrompt
 *    and drops the override.
 *  - The applied-rules list is the lightweight diff: which transforms
 *    actually changed the base (ids match PromptBoost.rules).
 *
 * The base is captured on the first chat send; before that the screen says
 * so and disables regeneration instead of inventing an empty artifact.
 */
@Composable
fun PromptBoostScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val lastBase = remember { PromptBoostStore.lastBase(context) }

    var text by remember {
        mutableStateOf(
            PromptBoostStore.resolveOrNull(context)
                ?: lastBase?.let { PromptBoost.boost(it) }
                ?: "",
        )
    }
    var override by remember { mutableStateOf(PromptBoostStore.isManualOverride(context)) }
    var baseHash by remember { mutableStateOf(PromptBoostStore.storedBaseHash(context)) }
    var savedNote by remember { mutableStateOf(false) }

    val appliedRules = remember(lastBase) {
        lastBase?.let { base -> PromptBoost.appliedRuleIds(base) } ?: emptyList()
    }

    SettingsScaffold(
        title = stringResource(R.string.settings_prompt_boost),
        onBack = onBack,
    ) {
        // ── Status ──────────────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.prompt_boost_section_status),
        ) {
            SettingsValueRow(
                title = stringResource(R.string.prompt_boost_status_mode),
                value = stringResource(
                    if (override) R.string.prompt_boost_status_override
                    else R.string.prompt_boost_status_auto,
                ),
            )
            SettingsValueRow(
                title = stringResource(R.string.prompt_boost_status_rules),
                value = PromptBoost.RULES_VERSION.toString(),
            )
            SettingsValueRow(
                title = stringResource(R.string.prompt_boost_status_hash),
                value = baseHash.take(12).ifEmpty { "—" },
                showDivider = false,
            )
        }

        // ── Artifact text ───────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.prompt_boost_section_text),
            footer = stringResource(R.string.prompt_boost_footer_edit),
        ) {
            SettingsCardBlock {
                SectionTextField(
                    value = text,
                    onValueChange = { text = it; savedNote = false },
                    singleLine = false,
                    maxLines = 24,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                Spacer(Modifier.height(10.dp))
                MinisButton(
                    onClick = {
                        PromptBoostStore.saveManual(context, text)
                        override = true
                        savedNote = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = text.isNotBlank(),
                ) { Text(stringResource(R.string.prompt_boost_save)) }
                Spacer(Modifier.height(6.dp))
                MinisButton(
                    onClick = {
                        val base = lastBase ?: return@MinisButton
                        text = PromptBoostStore.regenerate(context, base)
                        override = false
                        baseHash = PromptBoostStore.storedBaseHash(context)
                        savedNote = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = lastBase != null,
                ) { Text(stringResource(R.string.prompt_boost_regenerate)) }
                if (savedNote) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.prompt_boost_saved),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (lastBase == null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.prompt_boost_no_base),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ── Applied rules (the "what was removed" preview) ──────────────
        SettingsSection(
            header = stringResource(R.string.prompt_boost_applied_rules),
            footer = stringResource(R.string.prompt_boost_applied_rules_footer),
        ) {
            SettingsCardBlock {
                if (appliedRules.isEmpty()) {
                    Text(
                        text = stringResource(R.string.prompt_boost_no_base),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val byId = PromptBoost.rules.associateBy { it.id }
                    appliedRules.forEachIndexed { idx, id ->
                        Text(
                            text = "• $id — ${byId[id]?.summary ?: ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(
                                bottom = if (idx == appliedRules.lastIndex) 0.dp else 6.dp,
                            ),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }
}