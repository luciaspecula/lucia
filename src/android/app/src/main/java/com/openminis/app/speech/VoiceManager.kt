package com.openminis.app.speech

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.openminis.app.R
import com.openminis.app.logging.AppLogger

/**
 * [T-lucia-voice-8.5] Wave 8.5 — local voice foundation, process singleton.
 *
 * ON-REQUEST lifecycle ("по запросу"):
 *  - [attach] only stores the application context (called from MinisApp);
 *    NO TextToSpeech / ONNX object is created there.
 *  - the first [speak] lazily creates the selected [VoiceEngine];
 *  - every speak re-arms an idle timer; after [IDLE_SHUTDOWN_MS] with no
 *    new speak AND nothing in flight, the engine is released (TTS shutdown)
 *    so it neither sits in memory nor keeps the device warm;
 *  - if speech is still in flight when the timer fires, the check re-arms
 *    instead of cutting the utterance.
 *
 * Engine choice follows [VoiceSettings.engine]; PIPER falls back to SYSTEM
 * while [PiperOnnxEngine] has no model/phonemizer — never to a cloud voice.
 *
 * All engine mutations run on the main thread; the object itself holds no
 * heavy state between idle windows (just the context + a Handler).
 */
object VoiceManager {

    private const val TAG = "VoiceManager"

    /** Idle window after the last speak before the engine is shut down. */
    const val IDLE_SHUTDOWN_MS = 60_000L

    @Volatile
    private var appContext: Context? = null

    private val main = Handler(Looper.getMainLooper())

    /** Live engine instance; null while idle-released. Main-thread only. */
    private var engine: VoiceEngine? = null

    /**
     * [T-lucia-voice-b1] Idle release now lives in the shared
     * [VoiceIdleRelease] — the same policy also guards the playback layer's
     * system engine inside [ReadAloudPlayer].
     */
    private val idle = VoiceIdleRelease(
        isBusy = { engine?.isBusy == true },
        onRelease = {
            engine?.let {
                it.release()
                engine = null
                AppLogger.info(TAG, "voice engine released after ${IDLE_SHUTDOWN_MS / 1000}s idle")
            }
        },
    )

    /** Lightweight: store the app context, create nothing. */
    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Speak [text] with the persisted settings. No-op when mode is OFF or
     * the text is blank. Creates the engine lazily on first use.
     * Callers pass already-sanitized plain text (see [VoiceTextSanitizer]).
     */
    fun speak(text: String) {
        val ctx = appContext
        if (ctx == null) {
            AppLogger.warning(TAG, "speak ignored: attach() not called")
            return
        }
        if (text.isBlank()) return
        val s = VoiceSettings.load(ctx)
        if (s.mode == VoiceMode.OFF) return
        speakInternal(text, s)
    }

    /**
     * Speak a short sample with [voiceId] (null = auto), ignoring the mode
     * switch — the settings picker must be able to audition a voice even
     * while voice output is OFF. Same lazy engine + idle release as [speak].
     */
    fun previewVoice(voiceId: String?) {
        val ctx = appContext ?: return
        val s = VoiceSettings.load(ctx).copy(voiceId = voiceId)
        speakInternal(ctx.getString(R.string.voice_preview_sample), s)
    }

    /**
     * Audition a specific Piper voice WITHOUT persisting the choice — the
     * settings list lets the user hear a voice before selecting it. Falls
     * back to system (with the usual hint) if the model is not downloaded.
     */
    fun previewPiperVoice(piperVoiceId: String) {
        val ctx = appContext ?: return
        val s = VoiceSettings.load(ctx).copy(
            engine = VoiceEngineKind.PIPER,
            piperVoice = PiperModelManager.normalize(piperVoiceId),
        )
        speakInternal(ctx.getString(R.string.voice_preview_sample), s)
    }

    private fun speakInternal(text: String, s: VoiceSettings) {
        main.post {
            val ctx = appContext ?: return@post
            var e = engine
            if (e != null && e.id != effectiveKind(ctx, s).id) {
                // Engine kind changed in settings — swap without leaking.
                e.release()
                e = null
                engine = null
            }
            if (e == null) {
                e = createEngine(ctx, s)
                engine = e
            }
            e.speak(text, s)
            idle.arm()
        }
    }

    /** One-shot «download the model» hint per process (see effectiveKind). */
    @Volatile private var piperModelHintShown = false

    /**
     * PIPER degrades to SYSTEM when the voice model has not been downloaded
     * yet — never to a cloud voice. The user gets a one-time actionable hint
     * instead of silence or a cryptic log line.
     */
    private fun effectiveKind(ctx: Context, s: VoiceSettings): VoiceEngineKind =
        if (s.engine == VoiceEngineKind.PIPER && !PiperModelManager.isReady(ctx, s.piperVoice)) {
            AppLogger.info(TAG, "piper selected but model not downloaded — falling back to system (on-device)")
            if (!piperModelHintShown) {
                piperModelHintShown = true
                main.post {
                    runCatching {
                        android.widget.Toast.makeText(
                            ctx,
                            ctx.getString(R.string.voice_piper_need_model),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            VoiceEngineKind.SYSTEM
        } else {
            s.engine
        }

    private fun createEngine(ctx: Context, s: VoiceSettings): VoiceEngine =
        when (effectiveKind(ctx, s)) {
            VoiceEngineKind.PIPER -> PiperOnnxEngine(ctx)
            VoiceEngineKind.SYSTEM -> SystemTtsEngine(ctx)
        }

    /** Stop speech now; the engine itself is idle-released on the usual timer. */
    fun stop() {
        main.post {
            engine?.stop()
            idle.arm()
        }
    }

    /**
     * Selectable voices for the settings picker: RU, on-device only.
     * Uses a probe engine (the catalog spins a throwaway TTS and shuts it
     * down), so listing voices never leaves an engine resident.
     */
    suspend fun availableVoices(): List<VoiceOption> {
        val ctx = appContext ?: return emptyList()
        val s = VoiceSettings.load(ctx)
        val probe = createEngine(ctx, s)
        val all = runCatching { probe.availableVoices() }.getOrDefault(emptyList())
        if (probe !== engine) probe.release()
        return all.filter { it.localeTag.substringBefore('-').lowercase() == "ru" }
    }

    // ── Settings mutators (persist + apply) ────────────────────────────────

    fun setMode(mode: VoiceMode) {
        val ctx = appContext ?: return
        VoiceSettings.setMode(ctx, mode)
        if (mode == VoiceMode.OFF) {
            // Off means off: stop speech AND drop the engine immediately.
            main.post {
                engine?.release()
                engine = null
                idle.cancel()
            }
        }
    }

    fun setRate(rate: Float) {
        appContext?.let { VoiceSettings.setRate(it, rate) }
    }

    fun setPitch(pitch: Float) {
        appContext?.let { VoiceSettings.setPitch(it, pitch) }
    }

    fun setVoice(voiceId: String?) {
        appContext?.let { VoiceSettings.setVoice(it, voiceId) }
    }

    fun setEngine(kind: VoiceEngineKind) {
        appContext?.let { VoiceSettings.setEngine(it, kind) }
    }

    fun setPiperVoice(voiceId: String) {
        appContext?.let { VoiceSettings.setPiperVoice(it, voiceId) }
    }

    // ── Playback layer entry point ─────────────────────────────────────────

    /**
     * [T-lucia-voice-b1] Wave B1 — the facade is the single creation point
     * for the read-aloud playback layer (reply streaming in ChatScreen and
     * the lazy selection/gutter player). The player itself is cheap to
     * construct: its system TTS engine binds lazily on the first utterance
     * and is idle-released through the same [VoiceIdleRelease] policy this
     * facade uses for its request-scoped engines.
     */
    fun createReadAloudPlayer(context: Context): ReadAloudPlayer =
        ReadAloudPlayer(context.applicationContext)
}
