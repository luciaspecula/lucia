package com.openminis.app.speech

import android.content.Context
import com.openminis.app.logging.AppLogger

/**
 * [T-lucia-voice-8.5] Wave 8.5 — STUB for Piper neural TTS on ONNX Runtime.
 *
 * What is already in place:
 *  - `com.microsoft.onnxruntime:onnxruntime-android:1.20.0` is a dependency
 *    in app/build.gradle (added for the embedder; Piper reuses it).
 *
 * What is still MISSING before this engine can speak (next, native step):
 *  1. espeak-ng phonemizer — Piper models consume IPA phonemes, not raw
 *     text. Needs espeak-ng compiled for Android (JNI/.so per ABI) plus its
 *     phontab/phondata files in assets, and a small Kotlin bridge
 *     text → phoneme ids (see piper-phonemize upstream).
 *  2. A voice model pair in filesDir: `<voice>.onnx` + `<voice>.onnx.json`
 *     (e.g. ru_RU-irina-medium / ru_RU-dmitri-medium from
 *     huggingface.co/rhasspy/piper-voices). Download is user-initiated;
 *     nothing is bundled or fetched silently.
 *  3. Inference wiring: OrtSession.run(token ids) → PCM float buffer →
 *     AudioTrack (STREAM_MUSIC, sample rate from the model json).
 *
 * Until (1)+(2) exist this engine reports «недоступно» and never speaks;
 * [VoiceManager] falls back to [SystemTtsEngine] so the user is not muted.
 * STRICTLY on-device: no cloud fallback, ever.
 */
class PiperOnnxEngine(context: Context) : VoiceEngine {

    companion object {
        private const val TAG = "PiperOnnxEngine"

        /** Where a downloaded voice model would live once the flow exists. */
        fun modelDir(context: Context): java.io.File =
            java.io.File(context.applicationContext.filesDir, "piper-voices")
    }

    private val appContext: Context = context.applicationContext

    override val id: String get() = VoiceEngineKind.PIPER.id

    /**
     * Available only when a model pair AND the phonemizer bridge are present.
     * The phonemizer is not integrated yet, so this is false even if a user
     * drops a model file in place — honest «недоступно», not a crash.
     */
    override val isAvailable: Boolean
        get() = false // TODO(8.6): phonemizerReady && modelDir(appContext).listFiles()?.any { it.name.endsWith(".onnx") } == true

    override val isBusy: Boolean get() = false

    override fun speak(text: String, settings: VoiceSettings) {
        AppLogger.warning(TAG, "speak unavailable: Piper needs espeak-ng phonemizer + model.onnx (not integrated yet)")
    }

    override fun stop() { /* nothing playing */ }

    override suspend fun availableVoices(): List<VoiceOption> = emptyList()

    override fun release() { /* TODO(8.6): close OrtSession + AudioTrack */ }
}
