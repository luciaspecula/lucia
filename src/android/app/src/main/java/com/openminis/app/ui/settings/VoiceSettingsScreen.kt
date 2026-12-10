package com.openminis.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.speech.PiperModelManager
import com.openminis.app.speech.VoiceEngineKind
import com.openminis.app.speech.VoiceManager
import kotlinx.coroutines.launch
import com.openminis.app.speech.VoiceMode
import com.openminis.app.speech.VoiceOption
import com.openminis.app.speech.VoiceSettings
import java.util.Locale

/**
 * [T-lucia-voice-8.5] Wave 8.5 — Settings › Voice.
 *
 * Mode (off / on request / read aloud), rate + pitch sliders, a picker of
 * installed RU on-device voices with a per-row «preview» button, and the
 * engine choice (system today; Piper shown but disabled until the native
 * model + espeak-ng step lands). Everything is local — no cloud TTS.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSettingsScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(VoiceSettings.load(context)) }
    var voices by remember { mutableStateOf<List<VoiceOption>>(emptyList()) }
    var voicesLoaded by remember { mutableStateOf(false) }
    val piperState by PiperModelManager.state.collectAsState()

    LaunchedEffect(Unit) {
        VoiceManager.attach(context)
        voices = runCatching { VoiceManager.availableVoices() }.getOrDefault(emptyList())
        voicesLoaded = true
    }

    fun update(next: VoiceSettings) {
        settings = next
        VoiceSettings.save(context, next)
        if (next.mode == VoiceMode.OFF) VoiceManager.setMode(VoiceMode.OFF)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.voice_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            // ── Mode ──────────────────────────────────────────────────────
            SectionTitle(stringResource(R.string.voice_mode_title))
            ModeRow(
                title = stringResource(R.string.voice_mode_off),
                subtitle = stringResource(R.string.voice_mode_off_desc),
                selected = settings.mode == VoiceMode.OFF,
            ) { update(settings.copy(mode = VoiceMode.OFF)) }
            ModeRow(
                title = stringResource(R.string.voice_mode_on_request),
                subtitle = stringResource(R.string.voice_mode_on_request_desc),
                selected = settings.mode == VoiceMode.ON_REQUEST,
            ) { update(settings.copy(mode = VoiceMode.ON_REQUEST)) }
            ModeRow(
                title = stringResource(R.string.voice_mode_read_aloud),
                subtitle = stringResource(R.string.voice_mode_read_aloud_desc),
                selected = settings.mode == VoiceMode.READ_ALOUD,
            ) { update(settings.copy(mode = VoiceMode.READ_ALOUD)) }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // ── Rate / pitch ──────────────────────────────────────────────
            SectionTitle(stringResource(R.string.voice_rate_title))
            SliderRow(
                value = settings.rate,
                label = String.format(Locale.getDefault(), "%.2f×", settings.rate),
            ) { update(settings.copy(rate = it)) }
            SectionTitle(stringResource(R.string.voice_pitch_title))
            SliderRow(
                value = settings.pitch,
                label = String.format(Locale.getDefault(), "%.2f×", settings.pitch),
            ) { update(settings.copy(pitch = it)) }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // ── Engine ────────────────────────────────────────────────────
            SectionTitle(stringResource(R.string.voice_engine_title))
            ModeRow(
                title = stringResource(R.string.voice_engine_system),
                subtitle = null,
                selected = settings.engine == VoiceEngineKind.SYSTEM,
            ) { update(settings.copy(engine = VoiceEngineKind.SYSTEM)) }
            // Piper: real on-device neural TTS (sherpa-onnx). Selectable at
            // any time; without the downloaded model VoiceManager falls back
            // to system with a «download the model» hint.
            val piperInstalled = piperState is PiperModelManager.State.Ready ||
                PiperModelManager.isInstalled(context)
            ModeRow(
                title = stringResource(R.string.voice_engine_piper),
                subtitle = if (piperInstalled) {
                    stringResource(R.string.voice_piper_model_ready)
                } else {
                    stringResource(R.string.voice_piper_model_missing)
                },
                selected = settings.engine == VoiceEngineKind.PIPER,
            ) { update(settings.copy(engine = VoiceEngineKind.PIPER)) }
            if (settings.engine == VoiceEngineKind.PIPER) {
                PiperModelSection(installed = piperInstalled, state = piperState)
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            // ── Voice picker (RU, on-device only) ─────────────────────────
            SectionTitle(stringResource(R.string.voice_pick_title))
            VoiceRow(
                title = stringResource(R.string.voice_pick_auto),
                subtitle = null,
                selected = settings.voiceId == null,
                onSelect = { update(settings.copy(voiceId = null)) },
                onPreview = { VoiceManager.previewVoice(null) },
            )
            for (v in voices) {
                VoiceRow(
                    title = v.label,
                    subtitle = v.localeTag,
                    selected = settings.voiceId == v.id,
                    onSelect = { update(settings.copy(voiceId = v.id)) },
                    onPreview = { VoiceManager.previewVoice(v.id) },
                )
            }
            if (voicesLoaded && voices.isEmpty()) {
                Text(
                    text = stringResource(R.string.voice_no_ru_voices),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.voice_footer_local_only),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun ModeRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    enabled: Boolean = true,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect, enabled = enabled)
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SliderRow(
    value: Float,
    label: String,
    onChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = 0.5f..2.0f,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun VoiceRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onPreview) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = stringResource(R.string.voice_preview),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
/**
 * [T-lucia-voice-8.5] Piper voice model block: download button with live
 * progress, «ready» state with an audition button, retry on failure.
 * The model (~64 MB) is fetched once into filesDir/piper-voices; synthesis
 * afterwards is fully offline.
 */
@Composable
private fun PiperModelSection(
    installed: Boolean,
    state: PiperModelManager.State,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        when {
            state is PiperModelManager.State.Downloading -> {
                Text(
                    text = stringResource(R.string.voice_piper_downloading, state.percent),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { state.percent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            installed -> {
                Text(
                    text = stringResource(R.string.voice_piper_model_ready),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(onClick = { VoiceManager.previewVoice(null) }) {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.voice_preview))
                }
            }
            else -> {
                if (state is PiperModelManager.State.Failed) {
                    Text(
                        text = stringResource(R.string.voice_piper_download_failed, state.message),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                Button(onClick = { scope.launch { PiperModelManager.download(context) } }) {
                    Text(
                        stringResource(
                            if (state is PiperModelManager.State.Failed) R.string.voice_piper_retry
                            else R.string.voice_piper_download,
                        ),
                    )
                }
            }
        }
    }
}