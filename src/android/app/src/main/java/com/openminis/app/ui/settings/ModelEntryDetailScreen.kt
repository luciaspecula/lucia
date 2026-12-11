package com.openminis.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.openminis.app.data.model.ModelOverrides
import com.openminis.app.data.model.effectiveInputModalities
import com.openminis.app.data.model.effectiveOutputModalities
import com.openminis.app.data.model.normalizeModalityName
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.components.RowLabel
import com.openminis.app.ui.components.SectionTextField
import com.openminis.app.R
import com.openminis.app.ui.components.MinisButton
import com.openminis.app.ui.components.MinisTextButton

/**
 * Detail / edit screen for a single ModelEntry. T210: brought to iOS
 * parity with five inset-grouped sections — Identity, Capabilities,
 * Visibility, Input Modality, Output Modality (+ optional Reset). The
 * data layer (`ModelOverrides.contextWindow`, `supportsReasoning`,
 * `inputModalities`, `outputModalities`) was already in place; pre-T210
 * the UI only exposed displayName / maxOutputTokens / hidden, which
 * meant Android users had no way to override the things iOS lets them
 * tweak (context window, thinking flag, per-modality enablement).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelEntryDetailScreen(
    instanceId: String,
    entryId: String,
    providerRepository: ProviderRepository,
    onBack: () -> Unit,
) {
    val config by providerRepository.config.collectAsState()
    val entry = config.modelEntries.find { it.id == entryId && it.providerInstanceId == instanceId }
    val instance = config.instances.find { it.id == instanceId }

    if (entry == null) {
        onBack()
        return
    }

    val baseModel = entry.baseModel
    val overrides = entry.overrides

    var modelId by remember { mutableStateOf(baseModel.id) }
    var displayName by remember { mutableStateOf(overrides.displayName ?: baseModel.displayName) }
    var displayNameTouched by remember { mutableStateOf(false) }
    var maxOutputTokensText by remember { mutableStateOf(overrides.maxOutputTokens?.toString() ?: "") }
    var contextWindowText by remember { mutableStateOf(overrides.contextWindow?.toString() ?: "") }
    var thinkingEnabled by remember {
        mutableStateOf(overrides.supportsReasoning ?: baseModel.supportsReasoning ?: false)
    }
    // [T-model-override-silent-drop] "Did the user touch this control?" — the
    // only thing that distinguishes a deliberate choice from an untouched
    // default on a control with no empty state. See the save block below.
    var thinkingTouched by remember { mutableStateOf(false) }
    // [T-frontier-boost] Per-model harness prompt mode, shown right next to
    // the thinking control. Same touched-flag intent rule as the switches:
    // an untouched Save keeps whatever override already existed.
    var promptBoost by remember {
        mutableStateOf(
            com.openminis.app.agent.PromptBoost.normalizeMode(overrides.promptMode) ==
                com.openminis.app.agent.PromptBoost.MODE_BOOST,
        )
    }
    var promptModeTouched by remember { mutableStateOf(false) }
    // [T-android-custom-headers-ui] "Key: Value" per line; seeded from the
    // stored overrides so a save without edits round-trips them unchanged.
    var headersText by remember { mutableStateOf(headersToText(overrides.customHeaders)) }
    var isHidden by remember { mutableStateOf(entry.isHidden) }
    var showQuickTest by remember { mutableStateOf(false) }

    // Modality state — derive from override-or-base so the toggles reflect
    // what the model actually supports today, then let the user flip from
    // there. A null override means "inherit baseModel" (data-layer
    // contract); on save we only persist a non-null list when it diverges
    // from the inherited set.
    // Defensive normalization: pre-T213 SharedPreferences may hold suffixed strings
    // (`image_input`) saved before the parse-boundary fix, which would silently fail
    // the bare-name `"image" in effectiveInput` checks below.
    // [T-android-modality-provider-fallback] Fall back to the provider default
    // when the model declares nothing, so a model models.dev has not catalogued
    // yet (Fable 5.1 on its release day) shows its real capabilities instead of
    // every switch OFF. Precedence is unchanged above that: a user override
    // still wins, then the model's own list, and only then the provider table.
    val effectiveInput = (
        overrides.inputModalities
            ?: baseModel.effectiveInputModalities
            ?: emptyList()
        ).map { it.normalizeModalityName() }
    val effectiveOutput = (
        overrides.outputModalities
            ?: baseModel.effectiveOutputModalities
            ?: emptyList()
        ).map { it.normalizeModalityName() }
    var imageInput by remember { mutableStateOf("image" in effectiveInput) }
    var pdfInput by remember { mutableStateOf("pdf" in effectiveInput) }
    var audioInput by remember { mutableStateOf("audio" in effectiveInput) }
    var videoInput by remember { mutableStateOf("video" in effectiveInput) }
    var imageOutput by remember { mutableStateOf("image" in effectiveOutput) }
    var audioOutput by remember { mutableStateOf("audio" in effectiveOutput) }
    // One flag per dimension, not per switch: the override is a LIST covering
    // the whole dimension, so touching any one switch is a statement about the
    // whole set and the entire list must then be recorded.
    var inputModalitiesTouched by remember { mutableStateOf(false) }
    var outputModalitiesTouched by remember { mutableStateOf(false) }

    SettingsScaffold(
        title = stringResource(R.string.model_entry_model_detail),
        // [T-android-modeldetail-savecancel-ios-parity] iOS modal pattern
        // (ProviderInstanceDetailView toolbar): Cancel is a plain leading
        // text action, the title is centered, and Save is the single
        // emphasized trailing action — the filled pill is the MD3 analog of
        // iOS's semibold Save. No back arrow: Cancel and system back both
        // discard + pop.
        onBack = null,
        centerTitle = true,
        navigation = {
            MinisTextButton(
                onClick = onBack,
                modifier = Modifier.padding(start = 8.dp),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) { Text(stringResource(R.string.common_cancel)) }
        },
        actions = {
            MinisButton(
                onClick = {
                    // No baseline is computed here any more. It used to be
                    // `baseModel.effective*Modalities`, and [T-android-modality-provider-fallback]
                    // had already had to move it once — from the raw lists to the
                    // provider-fallback ones — because opening an un-catalogued model
                    // and pressing Save untouched compared {image,pdf} against {} and
                    // persisted a pointless override, freezing the entry so it no
                    // longer tracked the real modalities. The touched flag removes the
                    // comparison altogether, so that class of mismatch cannot recur:
                    // an untouched Save now writes nothing regardless of which
                    // baseline would have been chosen.
                    val newInputs = buildList {
                        if (imageInput) add("image")
                        if (pdfInput) add("pdf")
                        if (audioInput) add("audio")
                        if (videoInput) add("video")
                    }
                    val newOutputs = buildList {
                        if (imageOutput) add("image")
                        if (audioOutput) add("audio")
                    }
                    val newOverrides = buildModelOverrides(
                        existing = overrides,
                        displayNameText = displayName,
                        displayNameTouched = displayNameTouched,
                        maxOutputTokensText = maxOutputTokensText,
                        contextWindowText = contextWindowText,
                        thinkingEnabled = thinkingEnabled,
                        thinkingTouched = thinkingTouched,
                        inputModalities = newInputs,
                        inputModalitiesTouched = inputModalitiesTouched,
                        outputModalities = newOutputs,
                        outputModalitiesTouched = outputModalitiesTouched,
                        promptModeBoost = promptBoost,
                        promptModeTouched = promptModeTouched,
                        headersText = headersText,
                    )
                    val updated = if (entry.isCustom) {
                        entry.copy(baseModel = baseModel.copy(id = modelId), overrides = newOverrides, isHidden = isHidden)
                    } else {
                        entry.copy(overrides = newOverrides, isHidden = isHidden)
                    }
                    providerRepository.updateEntry(updated)
                    onBack()
                },
                modifier = Modifier.padding(end = 8.dp),
            ) { Text(stringResource(R.string.common_save)) }
        },
    ) {
        // ── Identity ────────────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.add_provider_identity),
            footer = if (entry.isCustom) stringResource(R.string.modeldetail_identity_footer_custom)
                     else stringResource(R.string.modeldetail_identity_footer_builtin),
        ) {
            SettingsCardBlock {
                RowLabel(text = stringResource(R.string.add_custom_model_model_id))
                SectionTextField(
                    value = modelId,
                    onValueChange = { if (entry.isCustom) modelId = it },
                    singleLine = true,
                    readOnly = !entry.isCustom,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
                Spacer(Modifier.height(12.dp))
                RowLabel(text = stringResource(R.string.model_entry_display_name))
                SectionTextField(
                    value = displayName,
                    onValueChange = { displayName = it; displayNameTouched = true },
                    singleLine = true,
                )
            }
            SettingsValueRow(
                title = stringResource(R.string.model_entry_provider),
                value = instance?.label ?: instanceId,
                showDivider = false,
            )
        }

        // ── Capabilities ────────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.modeldetail_section_capabilities),
            footer = stringResource(R.string.modeldetail_capabilities_footer),
        ) {
            SettingsCardBlock {
                RowLabel(text = stringResource(R.string.modeldetail_context_window))
                SectionTextField(
                    value = contextWindowText,
                    onValueChange = { contextWindowText = it.filter { c -> c.isDigit() } },
                    placeholder = baseModel.contextWindow?.toString()
                        ?: stringResource(R.string.modeldetail_provider_default),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(12.dp))
                RowLabel(text = stringResource(R.string.model_entry_max_output_tokens))
                SectionTextField(
                    value = maxOutputTokensText,
                    onValueChange = { maxOutputTokensText = it.filter { c -> c.isDigit() } },
                    placeholder = baseModel.maxOutputTokens?.toString()
                        ?: stringResource(R.string.modeldetail_provider_default),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                // Inline warning when the value exceeds the provider-reported
                // limit. The save still goes through so power users can probe
                // a higher cap; we just flag it.
                val enteredTokens = maxOutputTokensText.trim().toIntOrNull()
                val baseLimit = baseModel.maxOutputTokens
                if (enteredTokens != null && baseLimit != null && enteredTokens > baseLimit) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.modeldetail_max_tokens_exceeds_warning, baseLimit),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.8f),
                    )
                }
            }
            SettingsSwitchRow(
                title = stringResource(R.string.modeldetail_thinking),
                checked = thinkingEnabled,
                onCheckedChange = { thinkingEnabled = it; thinkingTouched = true },
                showDivider = false,
            )
            // [T-frontier-boost] «Обычный / Буст» — sits with the thinking
            // controls because both shape how the model reasons: thinking
            // sets the effort, prompt mode sets the harness text it reads.
            SettingsCardBlock {
                Text(
                    text = stringResource(R.string.modeldetail_prompt_mode),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                val modes = listOf(
                    false to R.string.modeldetail_prompt_mode_normal,
                    true to R.string.modeldetail_prompt_mode_boost,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { idx, (boost, labelRes) ->
                        SegmentedButton(
                            selected = promptBoost == boost,
                            onClick = { promptBoost = boost; promptModeTouched = true },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                            icon = {},
                        ) {
                            Text(stringResource(labelRes), maxLines = 1, softWrap = false)
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.modeldetail_prompt_mode_footer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        // ── Custom headers [T-android-custom-headers-ui] ────────────────
        SettingsSection(
            header = stringResource(R.string.modeldetail_custom_headers),
            footer = stringResource(R.string.modeldetail_custom_headers_footer),
        ) {
            SettingsCardBlock {
                SectionTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    placeholder = "X-Title: Lucia",
                    singleLine = false,
                    maxLines = 6,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            }
        }

        // ── Visibility ──────────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.model_entry_visibility),
            footer = stringResource(R.string.model_entry_hidden_models_won_t_appear_in_the_model_),
        ) {
            SettingsSwitchRow(
                title = stringResource(R.string.model_entry_hidden),
                checked = isHidden,
                onCheckedChange = { isHidden = it },
                showDivider = false,
            )
        }

        // ── Input Modality ──────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.modeldetail_section_input_modality),
            footer = stringResource(R.string.modeldetail_input_modality_footer),
        ) {
            SettingsSwitchRow(
                title = stringResource(R.string.modeldetail_image_input),
                checked = imageInput,
                onCheckedChange = { imageInput = it; inputModalitiesTouched = true },
            )
            SettingsSwitchRow(
                title = stringResource(R.string.modeldetail_pdf_input),
                checked = pdfInput,
                onCheckedChange = { pdfInput = it; inputModalitiesTouched = true },
            )
            SettingsSwitchRow(
                title = stringResource(R.string.modeldetail_audio_input),
                checked = audioInput,
                onCheckedChange = { audioInput = it; inputModalitiesTouched = true },
            )
            SettingsSwitchRow(
                title = stringResource(R.string.modeldetail_video_input),
                checked = videoInput,
                onCheckedChange = { videoInput = it; inputModalitiesTouched = true },
                showDivider = false,
            )
        }

        // ── Output Modality ─────────────────────────────────────────────
        SettingsSection(
            header = stringResource(R.string.modeldetail_section_output_modality),
            footer = stringResource(R.string.modeldetail_output_modality_footer),
        ) {
            SettingsSwitchRow(
                title = stringResource(R.string.modeldetail_image_output),
                checked = imageOutput,
                onCheckedChange = { imageOutput = it; outputModalitiesTouched = true },
            )
            SettingsSwitchRow(
                title = stringResource(R.string.modeldetail_audio_output),
                checked = audioOutput,
                onCheckedChange = { audioOutput = it; outputModalitiesTouched = true },
                showDivider = false,
            )
        }

        // ── Quick Test ──
        SettingsSection(
            footer = stringResource(R.string.quicktest_footer),
        ) {
            SettingsRow(
                title = stringResource(R.string.quicktest_button),
                icon = Icons.Outlined.Bolt,
                showChevron = false,
                showDivider = false,
                onClick = { showQuickTest = true },
            )
        }

        // ── Reset (only for built-in models that have been customized) ──
        if (!entry.isCustom && entry.isUserModified) {
            SettingsSection(
                footer = stringResource(R.string.model_entry_restores_the_provider_reported_display_n),
            ) {
                SettingsRow(
                    title = stringResource(R.string.model_entry_reset_to_default),
                    titleColor = MaterialTheme.colorScheme.error,
                    showChevron = false,
                    showDivider = false,
                    onClick = {
                        providerRepository.updateEntry(entry.copy(overrides = ModelOverrides(), isHidden = false))
                        onBack()
                    },
                )
            }
        }

        Spacer(Modifier.height(20.dp))
    }

    if (showQuickTest) {
        com.openminis.app.ui.components.QuickTestSheet(
            entry = entry,
            providerRepository = providerRepository,
            onDismiss = { showQuickTest = false },
        )
    }
}

/**
 * Decides which override fields the model detail screen persists on Save.
 *
 * [T-model-override-silent-drop] Record an override when the USER EXPRESSED AN
 * INTENT, not when the value happens to differ from today's API value. iOS fixed
 * the same defect in `ProviderInstanceDetailView` (4ef8a48d7).
 *
 * The old rule compared each field against `baseModel` while the controls LOAD
 * from override-or-base. That asymmetry closes a loop which drops intent two ways:
 *
 *  1. Setting a value equal to today's auto value records no override at all, so
 *     the next vendor bump shows straight through. This is the reported case: a
 *     context window typed as 400000 while the vendor also said 400000, which
 *     later read 1048576 after a refresh.
 *  2. An EXISTING override is cleared the moment the vendor catches up to it,
 *     because a no-op re-save then compares equal — and a later vendor flip
 *     loses the user's choice entirely.
 *
 * Two different mechanisms express intent, because the controls differ:
 *
 *  - `contextWindow` / `maxOutputTokens` are text fields, which HAVE an empty
 *    state, so "filled in" is expressible directly: any parsed value is recorded
 *    and empty means back to auto-detection, exactly as the footer promises.
 *    These were already correct and are deliberately unchanged — iOS adopted
 *    this behaviour from Android rather than the other way round.
 *  - Switches and modality lists have no empty state, so intent is carried by an
 *    explicit `touched` flag set from their change callbacks.
 *
 * An untouched control keeps whatever override already existed. It neither
 * invents one — so a never-touched field still inherits vendor updates, which is
 * what keeps [ModelOverrides.isEmpty] meaningful and preserves the fast path in
 * `ProviderConfig.model` — nor clears one, which is failure mode 2 above.
 *
 * This is marginally stronger than the iOS rule, which has no touched flag and
 * so still drops one case: toggling a switch away and back, ending on a value
 * equal to base with no prior override, records nothing there but is recorded
 * here. Every other case agrees across the two platforms. No serialized field
 * name or type changes, so the cross-platform wire format is untouched.
 */
internal fun buildModelOverrides(
    existing: ModelOverrides,
    displayNameText: String,
    displayNameTouched: Boolean,
    maxOutputTokensText: String,
    contextWindowText: String,
    thinkingEnabled: Boolean,
    thinkingTouched: Boolean,
    inputModalities: List<String>,
    inputModalitiesTouched: Boolean,
    outputModalities: List<String>,
    outputModalitiesTouched: Boolean,
    // [T-frontier-boost] Defaults keep older callers (unit tests) compiling;
    // untouched → carry the existing override, same rule as the switches.
    promptModeBoost: Boolean = false,
    promptModeTouched: Boolean = false,
    // [T-android-custom-headers-ui] Raw "Key: Value" lines from the editor.
    // null = untouched → keep whatever arrived via backup/iCloud sync.
    headersText: String? = null,
): ModelOverrides = ModelOverrides(
    displayName = if (displayNameTouched) {
        displayNameText.trim().takeIf { it.isNotEmpty() }
    } else {
        existing.displayName
    },
    maxOutputTokens = maxOutputTokensText.trim().toIntOrNull()?.takeIf { it > 0 },
    contextWindow = contextWindowText.trim().toIntOrNull()?.takeIf { it > 0 },
    supportsReasoning = if (thinkingTouched) thinkingEnabled else existing.supportsReasoning,
    inputModalities = if (inputModalitiesTouched) inputModalities else existing.inputModalities,
    outputModalities = if (outputModalitiesTouched) outputModalities else existing.outputModalities,
    // Carried through verbatim: this screen has no editor for any of them, so
    // every one is by definition untouched and the rule above applies. The
    // previous inline construction simply omitted them, which let them default
    // to null — a save from this screen silently wiped per-model tuning that
    // had arrived via backup import or iCloud sync (ProviderRepository reads
    // and writes all five). Naming them explicitly also means adding a sixth
    // field to ModelOverrides fails to compile here rather than quietly
    // resurrecting that wipe.
    maxThinkingLevel = existing.maxThinkingLevel,
    temperature = existing.temperature,
    topP = existing.topP,
    customHeaders = existing.customHeaders,
    extraBodyParams = existing.extraBodyParams,
    // [T-frontier-boost] "Normal" stores null (inherit), so an entry flipped
    // back to normal keeps ModelOverrides.isEmpty meaningful.
    promptMode = if (promptModeTouched) {
        if (promptModeBoost) com.openminis.app.agent.PromptBoost.MODE_BOOST else null
    } else {
        existing.promptMode
    },
)


/** Renders stored per-model headers back into "Key: Value" lines. */
internal fun headersToText(map: Map<String, String>?): String =
    map?.entries?.joinToString("\n") { "${it.key}: ${it.value}" } ?: ""

/**
 * Parses "Key: Value" lines into a header map. Blank lines and "#" comments are
 * skipped; the first colon splits, so values may contain colons (URLs, tokens).
 * Returns null when nothing usable is left — null means "send no custom headers"
 * and keeps [ModelOverrides.isEmpty] honest.
 */
internal fun parseHeaderLines(text: String): Map<String, String>? {
    val out = LinkedHashMap<String, String>()
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val idx = line.indexOf(':')
        if (idx <= 0) continue
        val key = line.substring(0, idx).trim()
        val value = line.substring(idx + 1).trim()
        if (key.isEmpty() || value.isEmpty()) continue
        out[key] = value
    }
    return out.ifEmpty { null }
}
