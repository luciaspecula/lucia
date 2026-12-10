package com.openminis.app.speech

import android.content.Context

/**
 * [T-lucia-voice-8.5] Wave 8.5 — local voice foundation, settings layer.
 *
 * Persisted in SharedPreferences file "lucia_voice". Everything here is
 * ON-DEVICE only: the system TTS engine today, Piper (ONNX) later. No cloud
 * voice is ever selected by these settings.
 */
enum class VoiceMode(val id: String) {
    /** Voice fully disabled (preview from the settings screen still works). */
    OFF("off"),

    /** Default: speak only when explicitly asked (a command / a tap). */
    ON_REQUEST("on_request"),

    /** Automatically read each finished assistant reply aloud. */
    READ_ALOUD("read_aloud");

    companion object {
        fun from(id: String?): VoiceMode =
            values().firstOrNull { it.id == id } ?: ON_REQUEST
    }
}

/** Which synthesis backend [VoiceManager] should use. */
enum class VoiceEngineKind(val id: String) {
    /** Android TextToSpeech with an installed on-device voice. */
    SYSTEM("system"),

    /** Piper neural TTS via sherpa-onnx (on-device); needs a downloaded model. */
    PIPER("piper");

    companion object {
        fun from(id: String?): VoiceEngineKind =
            values().firstOrNull { it.id == id } ?: SYSTEM
    }
}

data class VoiceSettings(
    val mode: VoiceMode = VoiceMode.ON_REQUEST,
    /** Speech rate, clamped to 0.5..2.0 (1.0 = engine default). */
    val rate: Float = 1.0f,
    /** Pitch, clamped to 0.5..2.0 (1.0 = engine default). */
    val pitch: Float = 1.0f,
    /** Engine voice name (TextToSpeech Voice.name); null = auto (best ru on-device). */
    val voiceId: String? = null,
    val engine: VoiceEngineKind = VoiceEngineKind.SYSTEM,
    /** Selected Piper voice (PiperModelManager catalog id); irina by default. */
    val piperVoice: String = PiperModelManager.DEFAULT_VOICE_ID,
) {
    companion object {
        const val PREFS = "lucia_voice"

        private const val KEY_MODE = "mode"
        private const val KEY_RATE = "rate"
        private const val KEY_PITCH = "pitch"
        private const val KEY_VOICE_ID = "voiceId"
        private const val KEY_ENGINE = "engine"
        private const val KEY_PIPER_VOICE = "piperVoice"

        fun load(ctx: Context): VoiceSettings {
            val p = ctx.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = VoiceSettings()
            return VoiceSettings(
                mode = VoiceMode.from(p.getString(KEY_MODE, d.mode.id)),
                rate = p.getFloat(KEY_RATE, d.rate).coerceIn(0.5f, 2.0f),
                pitch = p.getFloat(KEY_PITCH, d.pitch).coerceIn(0.5f, 2.0f),
                voiceId = p.getString(KEY_VOICE_ID, null)?.takeIf { it.isNotBlank() },
                engine = VoiceEngineKind.from(p.getString(KEY_ENGINE, d.engine.id)),
                piperVoice = PiperModelManager.normalize(p.getString(KEY_PIPER_VOICE, d.piperVoice)),
            )
        }

        fun save(ctx: Context, s: VoiceSettings) {
            ctx.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MODE, s.mode.id)
                .putFloat(KEY_RATE, s.rate.coerceIn(0.5f, 2.0f))
                .putFloat(KEY_PITCH, s.pitch.coerceIn(0.5f, 2.0f))
                .putString(KEY_VOICE_ID, s.voiceId?.takeIf { it.isNotBlank() })
                .putString(KEY_ENGINE, s.engine.id)
                .putString(KEY_PIPER_VOICE, PiperModelManager.normalize(s.piperVoice))
                .apply()
        }

        // ── Convenience read-modify-write helpers ──────────────────────────
        fun setMode(ctx: Context, mode: VoiceMode) =
            save(ctx, load(ctx).copy(mode = mode))

        fun setRate(ctx: Context, rate: Float) =
            save(ctx, load(ctx).copy(rate = rate.coerceIn(0.5f, 2.0f)))

        fun setPitch(ctx: Context, pitch: Float) =
            save(ctx, load(ctx).copy(pitch = pitch.coerceIn(0.5f, 2.0f)))

        fun setVoice(ctx: Context, voiceId: String?) =
            save(ctx, load(ctx).copy(voiceId = voiceId))

        fun setEngine(ctx: Context, engine: VoiceEngineKind) =
            save(ctx, load(ctx).copy(engine = engine))

        fun setPiperVoice(ctx: Context, voiceId: String) =
            save(ctx, load(ctx).copy(piperVoice = PiperModelManager.normalize(voiceId)))
    }
}
