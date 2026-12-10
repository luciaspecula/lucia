package com.openminis.app.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.openminis.app.logging.AppLogger

/**
 * [T-lucia-voice-8.5][T-lucia-voice-b1] Wave B1 — [VoiceEngine] backed by
 * Android's TextToSpeech, strictly with an INSTALLED on-device voice (never
 * `isNetworkConnectionRequired`, never a cloud engine).
 *
 * Consolidation: this used to be a SECOND full Android-TTS wrapper (~200
 * lines duplicating lazy bind, pre-init buffering, UtteranceProgressListener,
 * rate/pitch/voice application and shutdown from [TextToSpeechManager]).
 * It is now a THIN ADAPTER over [TextToSpeechManager] — the single low-level
 * TTS class in the app — translating the [VoiceSettings] domain onto it:
 *
 *  - rate/pitch  → the manager's setters, clamped by [VoiceSettings.clampRate]
 *    / [VoiceSettings.clampPitch] (the settings-domain clamp, one place);
 *  - voiceId     → [TextToSpeechManager.preferredVoiceName];
 *  - null voiceId→ [TextToSpeechManager.preferredVoiceLanguage] = "ru":
 *    best installed offline ru voice by quality, degrading to Locale("ru")
 *    — the exact 8.5 policy, now implemented once inside the manager;
 *  - QUEUE_FLUSH semantics, pre-init buffering and busy tracking come from
 *    the manager (speak buffers until onInit, isSpeaking flips on completion).
 *
 * Lazy by design: no TextToSpeech instance exists until the first [speak]
 * (throwaway probe instances from VoiceManager.availableVoices stay free).
 * [VoiceManager] calls [release] after the shared idle window.
 *
 * Threading: every call is posted to MAIN, matching both the manager's
 * confinement and the facade's; the manager's own binder-thread marshalling
 * handles the rest.
 */
class SystemTtsEngine(context: Context) : VoiceEngine {

    companion object {
        private const val TAG = "SystemTtsEngine"
    }

    private val appContext: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    /** Live manager; null until first speak / after idle release. Main-only. */
    private var manager: TextToSpeechManager? = null

    override val id: String get() = VoiceEngineKind.SYSTEM.id

    override val isAvailable: Boolean
        get() = manager?.initFailed != true

    override val isBusy: Boolean
        get() = manager?.let {
            // Speaking or queued (isSpeaking covers the pre-init buffer too),
            // or still binding — never release mid-utterance.
            it.isSpeaking.value || (!it.isInitialized && !it.initFailed)
        } == true

    override fun speak(text: String, settings: VoiceSettings) {
        if (text.isBlank()) return
        main.post {
            val m = manager ?: TextToSpeechManager().also {
                it.init(appContext)
                manager = it
            }
            if (m.initFailed) {
                AppLogger.warning(TAG, "speak dropped: engine init previously failed")
                return@post
            }
            m.speechRate = VoiceSettings.clampRate(settings.rate)
            m.speechPitch = VoiceSettings.clampPitch(settings.pitch)
            // Explicit pick wins; otherwise the best installed on-device ru
            // voice (see preferredVoiceLanguage) — never a network voice.
            m.preferredVoiceName = settings.voiceId
            m.preferredVoiceLanguage = "ru"
            // QUEUE_FLUSH + pre-init buffering live in the manager.
            m.speak(text)
        }
    }

    override fun stop() {
        main.post { manager?.stop() }
    }

    override suspend fun availableVoices(): List<VoiceOption> =
        // Reuses the process-cached catalog (spins a throwaway TTS, shuts it
        // down) — no long-lived engine is created just to list voices.
        SystemTtsVoiceCatalog.voices(appContext)
            .filter { !it.networkRequired }
            .map { VoiceOption(id = it.name, label = it.label, localeTag = it.locale.toLanguageTag()) }

    override fun release() {
        main.post {
            val m = manager ?: return@post
            manager = null
            m.shutdown()
            AppLogger.info(TAG, "TTS released after idle")
        }
    }
}
