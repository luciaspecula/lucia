package com.openminis.app.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.openminis.app.logging.AppLogger
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * [T-lucia-voice-8.5] Wave 8.5 — Piper neural TTS, fully on-device.
 *
 * Pipeline (no cloud anywhere):
 *   text → piper-phonemize (espeak-ng, JNI, data from the AAR assets)
 *        → IPA codepoints → sherpa-onnx OfflineTts (VITS/Piper, ONNX Runtime
 *        statically linked into libsherpa-onnx-jni.so)
 *        → float PCM → AudioTrack (16-bit mono).
 *
 * The ru voice model lives in filesDir/piper-voices and is downloaded on
 * user request by [PiperModelManager]; without it [isAvailable] is false,
 * speak() logs a clear «download the model» hint and [VoiceManager] falls
 * back to [SystemTtsEngine] so the user is never muted.
 *
 * Settings mapping: rate → VITS lengthScale (generation speed), pitch →
 * AudioTrack PlaybackParams pitch (speed-preserving, API 23+; minSdk 26).
 *
 * Lifecycle: the native OfflineTts session is created lazily on the first
 * speak and freed by [release], which VoiceManager calls after the idle
 * window — nothing stays resident while the voice is unused.
 */
class PiperOnnxEngine(context: Context) : VoiceEngine {

    companion object {
        private const val TAG = "PiperOnnxEngine"

        /** Where a downloaded voice model lives (kept for callers of 8.5 stub). */
        fun modelDir(context: Context, voiceId: String = PiperModelManager.DEFAULT_VOICE_ID): File =
            PiperModelManager.voiceDir(context, voiceId)

        /** espeak-ng data is extracted from AAR assets once per process. */
        @Volatile private var phonemizerInitialized = false
        private val phonemizerLock = Any()

        private fun ensurePhonemizer(context: Context) {
            if (phonemizerInitialized) return
            synchronized(phonemizerLock) {
                if (!phonemizerInitialized) {
                    // c-api: sample rate (>0) on first call, 0 if already
                    // initialized, -1 on failure.
                    val rc = piperPhonemizeInitialize(context)
                    check(rc >= 0) { "piper-phonemize init failed: rc=$rc" }
                    phonemizerInitialized = true
                }
            }
        }
    }

    private val appContext: Context = context.applicationContext

    // Lazy so throwaway probe instances (VoiceManager.availableVoices /
    // effectiveKind) never allocate a scope they will not use.
    private val scope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    @Volatile private var busy = false
    @Volatile private var cancelled = false
    @Volatile private var released = false
    @Volatile private var tts: OfflineTts? = null
    /** Voice id the live [tts] session was created for; swap on change. */
    @Volatile private var loadedVoiceId: String? = null
    @Volatile private var track: AudioTrack? = null
    private var job: Job? = null
    private val ttsLock = Any()

    override val id: String get() = VoiceEngineKind.PIPER.id

    /** True once the user has downloaded the selected voice model. */
    override val isAvailable: Boolean
        get() = PiperModelManager.isReady(
            appContext,
            VoiceSettings.load(appContext).piperVoice,
        )

    override val isBusy: Boolean get() = busy

    override fun speak(text: String, settings: VoiceSettings) {
        val voiceId = PiperModelManager.normalize(settings.piperVoice)
        if (!PiperModelManager.isReady(appContext, voiceId)) {
            AppLogger.warning(
                TAG,
                "piper speak skipped: voice model $voiceId not downloaded — " +
                    "Settings > Voice > Download model (filesDir/piper-voices)",
            )
            return
        }
        if (released) return
        stop() // QUEUE_FLUSH semantics
        cancelled = false
        busy = true
        val previous = job
        job = scope.launch {
            try {
                // A voice switch must not free the native session while a
                // previous generate() is still in flight — join it first.
                if (loadedVoiceId != null && loadedVoiceId != voiceId) {
                    runCatching { previous?.join() }
                }
                if (cancelled || released) return@launch
                val engine = ensureTts(voiceId)
                val espeakVoice = espeakVoiceFor(engine)
                val result = piperPhonemizeText(text, espeakVoice)
                    ?: error("phonemization failed for voice=$espeakVoice")
                val phonemes = try {
                    Array(result.numSentences) { i -> result.getPhonemes(i) }
                } finally {
                    result.close()
                }
                if (cancelled || released) return@launch
                val audio = engine.generateWithConfig(
                    text = "", // already phonemized
                    config = GenerationConfig(
                        speed = settings.rate.coerceIn(0.5f, 2.0f),
                        phonemeCodepoints = phonemes,
                    ),
                )
                if (cancelled || released) return@launch
                play(audio.samples, audio.sampleRate, settings.pitch)
            } catch (t: Throwable) {
                AppLogger.error(TAG, "piper synthesis failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                busy = false
            }
        }
    }

    override fun stop() {
        cancelled = true
        val t = track
        if (t != null) {
            runCatching { t.pause() }
            runCatching { t.flush() }
        }
    }

    override suspend fun availableVoices(): List<VoiceOption> =
        PiperModelManager.VOICES
            .filter { PiperModelManager.isReady(appContext, it.id) }
            .map {
                VoiceOption(
                    id = it.id,
                    label = "Piper · " + voiceLabel(it),
                    localeTag = "ru-RU",
                )
            }

    private fun voiceLabel(v: PiperModelManager.PiperVoice): String {
        val nameRes = when (v.id) {
            "ru_RU-irina-medium" -> com.openminis.app.R.string.voice_piper_voice_irina
            "ru_RU-denis-medium" -> com.openminis.app.R.string.voice_piper_voice_denis
            "ru_RU-dmitri-medium" -> com.openminis.app.R.string.voice_piper_voice_dmitri
            else -> com.openminis.app.R.string.voice_piper_voice_ruslan
        }
        val genderRes = if (v.female) {
            com.openminis.app.R.string.voice_piper_female
        } else {
            com.openminis.app.R.string.voice_piper_male
        }
        return appContext.getString(nameRes) + " (" + appContext.getString(genderRes) + ")"
    }

    override fun release() {
        released = true
        stop()
        val session = tts
        tts = null
        loadedVoiceId = null
        val pending = job
        // Never free the native session while generate() is in flight; join
        // the worker off the main thread, then free. Finalizer is the net.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { pending?.join() }
            runCatching { session?.release() }
            runCatching { scope.cancel() }
        }
    }

    // ── internals ──────────────────────────────────────────────────────────

    private fun ensureTts(voiceId: String): OfflineTts {
        tts?.let { if (loadedVoiceId == voiceId) return it }
        synchronized(ttsLock) {
            tts?.let { if (loadedVoiceId == voiceId) return it }
            check(!released) { "engine released" }
            ensurePhonemizer(appContext)
            // Voice changed (or first use): free the old session, load anew.
            val old = tts
            tts = null
            if (old != null) runCatching { old.release() }
            val dir = PiperModelManager.voiceDir(appContext, voiceId)
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = PiperModelManager.modelFile(appContext, voiceId).absolutePath,
                        tokens = File(dir, PiperModelManager.TOKENS_FILE).absolutePath,
                    ),
                    numThreads = 2,
                    debug = false,
                    provider = "cpu",
                ),
                maxNumSentences = 2,
            )
            val created = OfflineTts(assetManager = null, config = config)
            tts = created
            loadedVoiceId = voiceId
            return created
        }
    }

    /** Model metadata language → espeak-ng voice name (ru_RU / ru-RU → ru). */
    private fun espeakVoiceFor(engine: OfflineTts): String {
        val lang = runCatching { engine.lang() }.getOrDefault("")
        if (lang.isEmpty()) return "ru"
        val norm = lang.lowercase().replace('_', '-')
        return if (norm.startsWith("ru")) "ru" else norm
    }

    private fun play(samples: FloatArray, sampleRate: Int, pitch: Float) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(8 * 1024)
        val t = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build(),
            minBuf,
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        track = t
        try {
            if (pitch != 1.0f) {
                runCatching {
                    t.playbackParams = PlaybackParams()
                        .setSpeed(1.0f) // rate already applied at generation
                        .setPitch(pitch.coerceIn(0.5f, 2.0f))
                }
            }
            t.play()
            val chunk = 4096
            val pcm = ShortArray(chunk)
            var i = 0
            while (i < samples.size && !cancelled && !released) {
                val n = minOf(chunk, samples.size - i)
                for (j in 0 until n) {
                    val v = (samples[i + j].coerceIn(-1f, 1f) * 32767f).toInt()
                    pcm[j] = v.toShort()
                }
                t.write(pcm, 0, n)
                i += n
            }
            if (!cancelled && !released) {
                t.stop() // MODE_STREAM stop drains the remaining buffer
                // Wait for the tail so isBusy stays true until audio ends.
                val tailMs = (minBuf / 2) * 1000L / (sampleRate * 2L) + 150L
                var waited = 0L
                while (!cancelled && !released &&
                    t.playState == AudioTrack.PLAYSTATE_PLAYING && waited < tailMs + 5000L
                ) {
                    Thread.sleep(50)
                    waited += 50
                }
            }
        } finally {
            runCatching { t.release() }
            if (track === t) track = null
        }
    }
}