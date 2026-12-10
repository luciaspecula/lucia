package com.openminis.app.speech

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.openminis.app.logging.AppLogger
import java.util.Locale
import java.util.UUID

/**
 * [T-lucia-voice-8.5] Wave 8.5 — [VoiceEngine] backed by Android's
 * android.speech.tts.TextToSpeech, strictly with an INSTALLED on-device
 * voice (never `isNetworkConnectionRequired`, never a cloud engine).
 *
 * Lazy by design: no TextToSpeech instance exists until the first [speak].
 * [VoiceManager] calls [release] after an idle window so the bound TTS
 * service does not sit in memory (or keep the device warm) between uses.
 *
 * Threading: every TTS call happens on the MAIN thread (the engine's binder
 * callbacks are marshalled there too), so `tts`, the pre-init queue and the
 * busy flag need no cross-thread locking beyond @Volatile reads from the
 * manager's idle check.
 *
 * This class is intentionally separate from the older [TextToSpeechManager]
 * (which drives the streaming ReadAloudPlayer path): the 8.5 foundation is
 * request-scoped and idle-released, while that one is a long-lived player.
 */
class SystemTtsEngine(context: Context) : VoiceEngine {

    companion object {
        private const val TAG = "SystemTtsEngine"
    }

    private val appContext: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var initFailed = false

    @Volatile
    private var speaking = false

    /** Text that arrived while the engine was still binding. Flushed on init. */
    private val pending = mutableListOf<String>()

    /** Last settings applied to the bound engine — avoids re-setting voice each call. */
    private var appliedVoiceKey: String? = null

    override val id: String get() = VoiceEngineKind.SYSTEM.id

    override val isAvailable: Boolean
        get() = !initFailed

    override val isBusy: Boolean
        get() = speaking || pending.isNotEmpty() || (tts != null && !ready && !initFailed)

    override fun speak(text: String, settings: VoiceSettings) {
        if (text.isBlank()) return
        main.post { speakOnMain(text, settings) }
    }

    private fun speakOnMain(text: String, settings: VoiceSettings) {
        if (initFailed) {
            AppLogger.warning(TAG, "speak dropped: engine init previously failed")
            return
        }
        val engine = tts
        if (engine == null) {
            // First use: bind lazily; the utterance waits for onInit.
            pending.clear()
            pending.add(text)
            lastSettings = settings
            tts = TextToSpeech(appContext) { status ->
                main.post { onInit(status) }
            }
            return
        }
        if (!ready) {
            pending.clear() // speak() semantics: flush whatever came before
            pending.add(text)
            lastSettings = settings
            return
        }
        applySettings(engine, settings)
        val rc = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), UUID.randomUUID().toString())
        }.getOrDefault(TextToSpeech.ERROR)
        if (rc != TextToSpeech.SUCCESS) {
            AppLogger.warning(TAG, "speak rejected by engine (rc=$rc len=${text.length})")
            speaking = false
        }
    }

    private var lastSettings: VoiceSettings = VoiceSettings()

    private fun onInit(status: Int) {
        val engine = tts ?: return // released while binding
        if (status != TextToSpeech.SUCCESS) {
            initFailed = true
            pending.clear()
            AppLogger.warning(TAG, "TTS init failed (status=$status) — no usable system engine")
            return
        }
        ready = true
        runCatching {
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    main.post { speaking = true }
                }

                override fun onDone(utteranceId: String?) {
                    main.post { speaking = false }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    main.post { speaking = false }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    main.post { speaking = false }
                }
            })
        }
        val queued = pending.toList()
        pending.clear()
        for (t in queued) speakOnMain(t, lastSettings)
    }

    private fun applySettings(engine: TextToSpeech, settings: VoiceSettings) {
        runCatching { engine.setSpeechRate(settings.rate.coerceIn(0.5f, 2.0f)) }
        runCatching { engine.setPitch(settings.pitch.coerceIn(0.5f, 2.0f)) }
        val key = settings.voiceId ?: "<auto-ru>"
        if (key == appliedVoiceKey) return
        // Voice enumeration can throw on some OEM engines — degrade to locale.
        val onDevice = runCatching { engine.voices.orEmpty() }
            .getOrDefault(emptySet())
            .filter {
                !it.isNetworkConnectionRequired &&
                    it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
            }
        val chosen = settings.voiceId?.let { wanted -> onDevice.firstOrNull { it.name == wanted } }
            ?: onDevice.filter { it.locale.language == "ru" }.maxByOrNull { it.quality }
        if (chosen != null) {
            val rc = runCatching { engine.setVoice(chosen) }.getOrDefault(TextToSpeech.ERROR)
            if (rc == TextToSpeech.SUCCESS) {
                appliedVoiceKey = key
                return
            }
        }
        // Fallback: plain locale — still resolved to an installed offline voice
        // by the engine itself (LANG_MISSING_DATA would surface as speak rc).
        runCatching { engine.setLanguage(Locale("ru")) }
        appliedVoiceKey = key
    }

    override fun stop() {
        main.post {
            pending.clear()
            runCatching { tts?.stop() }
            speaking = false
        }
    }

    override suspend fun availableVoices(): List<VoiceOption> =
        // Reuses the process-cached catalog (spins a throwaway TTS, shuts it
        // down) — no long-lived engine is created just to list voices.
        SystemTtsVoiceCatalog.voices(appContext)
            .filter { !it.networkRequired }
            .map { VoiceOption(id = it.name, label = it.label, localeTag = it.locale.toLanguageTag()) }

    override fun release() {
        main.post {
            pending.clear()
            speaking = false
            ready = false
            appliedVoiceKey = null
            val engine = tts
            tts = null
            if (engine != null) {
                runCatching { engine.stop() }
                runCatching { engine.shutdown() }
                AppLogger.info(TAG, "TTS released after idle")
            }
        }
    }
}
