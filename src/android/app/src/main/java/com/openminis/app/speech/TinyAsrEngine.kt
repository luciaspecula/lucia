package com.openminis.app.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * [T-android-tinyasr] Локальный офлайн-движок распознавания речи на TinyASR
 * (TelegramMessenger/TinyASR, Rust-библиотека dkaraush/tinyasr, GPL-3.0).
 *
 * Аудио: AudioRecord 16 кГц mono PCM16, чанки по 100 мс → JNI sessionPush →
 * JSON-события tinyasr (commit / partial / replace / eou). Partial-текст
 * отдаётся в UI, на stop() — sessionFinish() и onFinal().
 *
 * Модели: файлы модели лежат в [modelDir] (см. [isReady]). Формат — ровно
 * те файлы, что публикуются в HF-репозитории TinyASR: en-ru-uk.tzf (38 МБ),
 * silero_vad.onnx (2.2 МБ), опционально tinypar.tpar.
 */
class TinyAsrEngine(private val appContext: Context) : SpeechRecognitionEngine {

    companion object {
        private const val TAG = "TinyAsrEngine"
        const val ENGINE_ID = "tinyasr"
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 1600 // 100 мс
        private const val MAX_RECORD_SECONDS = 120
        private const val BEAM = 4
        private const val MODEL_FILE = "en-ru-uk.tzf"
        private const val VAD_FILE = "silero_vad.onnx"
        private val MODEL_LANGS = listOf("en", "ru", "uk")

        /**
         * Папка с файлами модели. Сначала — shared-папка (filesDir/minis-global/
         * shared/...: её видно из песочницы, удобно для первых прогонов), потом
         * обычный filesDir/tinyasr (как у PiperModelManager).
         */
        fun modelDir(ctx: Context): File {
            val shared = File(ctx.filesDir, "minis-global/shared/lyusya/tinyasr")
            if (File(shared, MODEL_FILE).length() > 0) return shared
            return File(ctx.filesDir, "tinyasr")
        }

        /** Дешёвая проверка: файлы модели на месте. Вызывается часто. */
        fun isReady(ctx: Context): Boolean {
            val d = modelDir(ctx)
            return File(d, MODEL_FILE).length() > 0 && File(d, VAD_FILE).length() > 0
        }

        /** Загружет модели (один раз на процесс). 0 — ошибка. */
        @Volatile private var models: Long = 0L

        @Synchronized
        private fun ensureModels(ctx: Context): Long {
            if (models != 0L) return models
            val d = modelDir(ctx)
            val m = TinyAsrNative.load(
                File(d, MODEL_FILE).absolutePath,
                File(d, VAD_FILE).absolutePath,
                null,
            )
            if (m == 0L) {
                Log.w(TAG, "tinyasr load failed: ${TinyAsrNative.lastError()}")
                return 0L
            }
            val big = TinyAsrNative.pinBigCores()
            TinyAsrNative.setThreads(m, if (big in 1..8) big else 4)
            models = m
            return m
        }
    }

    @Volatile private var degraded = false
    private val recording = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    private var thread: Thread? = null

    override val id: String = ENGINE_ID
    override val displayName: String = "TinyASR (on-device)"
    override val isAvailable: Boolean get() = !degraded && isReady(appContext)
    override val supportsPartialResults: Boolean = true
    override val supportedLocales: List<Locale> = MODEL_LANGS.map { Locale(it) }

    override fun markDegraded() { degraded = true }
    override fun clearDegraded() { degraded = false }

    override fun start(locale: Locale, listener: SpeechRecognitionEngine.Listener) {
        if (!recording.compareAndSet(false, true)) {
            listener.onError(RecognitionError.RECOGNIZER_BUSY, "Already listening")
            return
        }
        cancelled.set(false)
        stopRequested = false
        val lang = langFor(locale)
        val t = Thread({ runSession(lang, listener, null) }, "tinyasr-capture")
        thread = t
        t.start()
    }

    override fun stop() {
        stopRequested = true
    }

    override fun cancel() {
        cancelled.set(true)
        stopRequested = true
    }

    override fun transcribeRetained(wav: ByteArray, locale: Locale, listener: SpeechRecognitionEngine.Listener) {
        if (!recording.compareAndSet(false, true)) {
            listener.onError(RecognitionError.RECOGNIZER_BUSY, "Already listening")
            return
        }
        cancelled.set(false)
        stopRequested = false
        val t = Thread({ runSession(langFor(locale), listener, wav) }, "tinyasr-retained")
        thread = t
        t.start()
    }

    private fun langFor(locale: Locale): String {
        val code = locale.language.lowercase()
        return if (code in MODEL_LANGS) code else "ru"
    }

    // ---------------------------------------------------------------- session

    private fun runSession(lang: String, listener: SpeechRecognitionEngine.Listener, retained: ByteArray?) {
        var session = 0L
        var recorder: AudioRecord? = null
        try {
            if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                listener.onError(RecognitionError.PERMISSION_DENIED, "RECORD_AUDIO permission is not granted")
                return
            }
            val m = try {
                ensureModels(appContext)
            } catch (t: Throwable) {
                Log.e(TAG, "native init failed", t)
                listener.onError(RecognitionError.UNKNOWN, "TinyASR native library is not loaded: ${t.message}")
                return
            }
            if (m == 0L) {
                listener.onError(RecognitionError.OEM_NO_SERVICE, "TinyASR model failed to load: ${TinyAsrNative.lastError()}")
                return
            }
            session = TinyAsrNative.sessionNew(m, lang, BEAM)
            if (session == 0L) {
                listener.onError(RecognitionError.UNKNOWN, TinyAsrNative.lastError())
                return
            }
            val st = TextState()

            if (retained != null) {
                // Повторная расшифровка сохранённого WAV (mono PCM16, свой заголовок).
                listener.onReadyForSpeech()
                val pcm = wavToPcm16(retained)
                feedPcm(pcm, session, st, listener, live = false)
                deliverFinal(session, st, listener, hadAudio = pcm.isNotEmpty())
                return
            }

            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) {
                listener.onError(RecognitionError.AUDIO_ERROR, "AudioRecord.getMinBufferSize failed: $minBuf")
                return
            }
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf * 4, CHUNK_SAMPLES * 2 * 4),
                )
            } catch (t: Throwable) {
                listener.onError(MicInUse.captureFailure(appContext), t.message)
                return
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                listener.onError(MicInUse.captureFailure(appContext), "AudioRecord not initialized")
                return
            }
            recorder = rec
            val buf = ShortArray(CHUNK_SAMPLES)
            rec.startRecording()
            listener.onReadyForSpeech()

            val maxSamples = SAMPLE_RATE * MAX_RECORD_SECONDS
            var total = 0
            var lastMicCheck = 0L
            while (!cancelled.get() && !stopRequested && total < maxSamples) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                val now = System.currentTimeMillis()
                if (now - lastMicCheck > 1000L) {
                    lastMicCheck = now
                    if (MicInUse.isSilenced(appContext, rec.audioSessionId)) {
                        listener.onError(RecognitionError.MIC_IN_USE, "Microphone is muted or in use by another app")
                        return
                    }
                }
                listener.onRmsDb(rmsDb(buf, n))
                val samples = FloatArray(n) { buf[it] / 32768f }
                TinyAsrNative.sessionPush(session, samples, 0, n)?.let { consumeEvents(it, st, listener, live = true) }
                total += n
            }
            rec.stop()
            rec.release()
            recorder = null
            if (cancelled.get()) return
            deliverFinal(session, st, listener, hadAudio = total > 0)
        } catch (t: Throwable) {
            if (!cancelled.get()) {
                Log.e(TAG, "session failed", t)
                listener.onError(RecognitionError.UNKNOWN, t.message)
            }
        } finally {
            try {
                recorder?.stop()
            } catch (_: Throwable) {
            }
            try {
                recorder?.release()
            } catch (_: Throwable) {
            }
            if (session != 0L) TinyAsrNative.sessionFree(session)
            recording.set(false)
        }
    }

    /** Финал сессии: sessionFinish → события → onFinal/onError. */
    private fun deliverFinal(session: Long, st: TextState, listener: SpeechRecognitionEngine.Listener, hadAudio: Boolean) {
        TinyAsrNative.sessionFinish(session)?.let { consumeEvents(it, st, listener, live = false) }
        val text = st.committed.toString().trim()
        if (text.isEmpty()) {
            if (hadAudio) listener.onError(RecognitionError.NO_MATCH, null)
            else listener.onError(RecognitionError.NO_MATCH, "No audio captured.")
            return
        }
        listener.onFinal(text)
    }

    private fun feedPcm(pcm: ShortArray, session: Long, st: TextState, listener: SpeechRecognitionEngine.Listener, live: Boolean) {
        var i = 0
        while (i < pcm.size) {
            val n = minOf(CHUNK_SAMPLES, pcm.size - i)
            val samples = FloatArray(n) { pcm[i + it] / 32768f }
            TinyAsrNative.sessionPush(session, samples, 0, n)?.let { consumeEvents(it, st, listener, live = live) }
            i += n
        }
    }

    // ------------------------------------------------------------- JSON events

    private class TextState {
        val committed = StringBuilder()
        var partial = ""
        var lastPartial = ""
    }

    private fun consumeEvents(json: String, st: TextState, listener: SpeechRecognitionEngine.Listener, live: Boolean) {
        if (json.isEmpty()) return
        val arr = try {
            JSONArray(json)
        } catch (t: Throwable) {
            return
        }
        for (i in 0 until arr.length()) {
            val ev: JSONObject = arr.optJSONObject(i) ?: continue
            when (ev.optString("type")) {
                "commit" -> appendWords(ev.optJSONArray("words"), st.committed)
                "replace" -> {
                    st.committed.setLength(0)
                    appendWords(ev.optJSONArray("words"), st.committed)
                }
                "partial" -> {
                    val sb = StringBuilder()
                    appendWords(ev.optJSONArray("open"), sb)
                    appendWords(ev.optJSONArray("tail"), sb)
                    st.partial = sb.toString().trim()
                    if (live) {
                        val full = displayText(st)
                        if (full.isNotEmpty() && full != st.lastPartial) {
                            st.lastPartial = full
                            listener.onPartial(full)
                        }
                    }
                }
                // "eou" (конец реплики) игнорируем: запись останавливает пользователь.
            }
        }
    }

    /** Слова: {"text","start","end","join"?}; join=true — без пробела перед словом. */
    private fun appendWords(words: JSONArray?, sb: StringBuilder) {
        if (words == null) return
        for (i in 0 until words.length()) {
            val w = words.optJSONObject(i) ?: continue
            val text = w.optString("text")
            if (text.isEmpty()) continue
            if (w.optBoolean("join", false)) {
                sb.append(text)
            } else {
                if (sb.isNotEmpty() && sb[sb.length - 1] != ' ' && sb[sb.length - 1] != '\n') sb.append(' ')
                sb.append(text)
            }
        }
    }

    private fun displayText(st: TextState): String {
        val head = st.committed.toString().trim()
        return if (head.isEmpty()) st.partial else if (st.partial.isEmpty()) head else "$head ${st.partial}"
    }

    // ------------------------------------------------------------------ audio

    /** Уровень как в Provider-движке: 20*log10(rms/32768)+50, clamps 0..12. */
    private fun rmsDb(buf: ShortArray, n: Int): Float {
        var sum = 0.0
        for (i in 0 until n) {
            val v = buf[i].toDouble()
            sum += v * v
        }
        val rms = sqrt(sum / max(1, n))
        if (rms <= 0.0) return 0f
        val db = 20.0 * log10(rms / 32768.0) + 50.0
        return db.coerceIn(0.0, 12.0).toFloat()
    }

    /** WAV mono PCM16 (44-байтовый заголовок) → сэмплы. */
    private fun wavToPcm16(wav: ByteArray): ShortArray {
        var offset = 12
        while (offset + 8 <= wav.size) {
            val id = String(wav, offset, 4, Charsets.US_ASCII)
            val size = le32(wav, offset + 4)
            if (id == "data") {
                offset += 8
                val bytes = minOf(size, wav.size - offset)
                val out = ShortArray(bytes / 2)
                for (i in out.indices) {
                    val lo = wav[offset + i * 2].toInt() and 0xFF
                    val hi = wav[offset + i * 2 + 1].toInt()
                    out[i] = ((hi shl 8) or lo).toShort()
                }
                return out
            }
            offset += 8 + size + (size and 1)
        }
        return ShortArray(0)
    }

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
}
