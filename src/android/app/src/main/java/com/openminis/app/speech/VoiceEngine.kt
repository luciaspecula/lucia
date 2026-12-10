package com.openminis.app.speech

/**
 * [T-lucia-voice-8.5] Wave 8.5 — local voice foundation, engine contract.
 *
 * A VoiceEngine is a LOCAL (on-device) speech synthesizer. Implementations:
 *  - [SystemTtsEngine] — Android TextToSpeech with an installed offline voice;
 *  - [PiperOnnxEngine] — Piper neural TTS over ONNX Runtime (stub for now).
 *
 * Cloud TTS is deliberately out of scope: no implementation may route audio
 * or text through a network service.
 *
 * Lifecycle contract (driven by [VoiceManager]):
 *  - engines are created LAZILY on the first [speak];
 *  - [release] must free every native/binder resource (TTS shutdown, ONNX
 *    session close) so nothing stays resident while the voice is idle;
 *  - [isBusy] tells the manager whether it is safe to release right now
 *    (true while an utterance is queued or being spoken).
 */
interface VoiceEngine {
    /** Stable kind id, matches [VoiceEngineKind.id]. */
    val id: String

    /** False when the backend cannot speak at all (e.g. Piper without a model). */
    val isAvailable: Boolean

    /** True while an utterance is pending or in flight — blocks idle release. */
    val isBusy: Boolean

    /** Speak [text] with the given settings (QUEUE_FLUSH semantics). */
    fun speak(text: String, settings: VoiceSettings)

    /** Stop current speech immediately; the engine stays usable. */
    fun stop()

    /**
     * Enumerate selectable voices. Implementations must return ON-DEVICE
     * voices only (network-required voices are filtered out).
     */
    suspend fun availableVoices(): List<VoiceOption>

    /** Free all resources. After release the instance must not be reused. */
    fun release()
}

/**
 * Engine-agnostic voice descriptor for the settings picker.
 * [id] is the stable engine voice name (TextToSpeech Voice.name / Piper model id).
 */
data class VoiceOption(
    val id: String,
    val label: String,
    val localeTag: String,
)
