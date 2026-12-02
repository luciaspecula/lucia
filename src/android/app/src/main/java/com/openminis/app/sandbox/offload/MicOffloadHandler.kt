package com.openminis.app.sandbox.offload

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * android-mic — слух как чувство, а не как подслушивание.
 *
 *   android-mic level [--duration SEC]   уровень шума: dBFS, оценка SPL, класс тишины
 *   android-mic record [--duration SEC] [--format wav|m4a]
 *
 * По умолчанию — только уровень и класс события (тихо / говорят / музыка / шум).
 * Никакой расшифровки:转录 — отдельный инструмент и отдельное согласие.
 */
class MicOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "level"

        return try {
            ensurePermission()?.let { return it }
            when (sub) {
                "level" -> ok(level(args), args)
                "record" -> ok(record(args), args)
                else -> NativeOffloadResult(2, "android-mic: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun ensurePermission(): NativeOffloadResult? {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return null
        runBlocking { OffloadPermissionManager.requestAndroidPermission(listOf(Manifest.permission.RECORD_AUDIO)) }
        return if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) null
        else error("permission_denied", "RECORD_AUDIO required")
    }

    private fun openRecord(sampleRate: Int): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val bufSize = maxOf(minBuf, sampleRate) // ~1 секунда
        return runCatching {
            @Suppress("MissingPermission")
            AudioRecord(
                MediaRecorder.AudioSource.MIC, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
            ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        }.getOrNull()
    }

    private fun level(args: OffloadArgs): JSONObject {
        val seconds = (args.get("duration")?.toDoubleOrNull() ?: 3.0).coerceIn(0.5, 30.0)
        val rate = 16000
        val rec = openRecord(rate) ?: return JSONObject().put("error", "mic_unavailable")
        val frames = (rate * seconds).toInt()
        val buf = ShortArray(1024)
        val windowMs = 100
        val perWindow = rate / 10
        val windows = JSONArray()
        var total = 0.0
        var count = 0
        var peak = 0
        var acc = 0.0
        var accN = 0
        var winPeakDb = Double.NEGATIVE_INFINITY

        try {
            @Suppress("MissingPermission") rec.startRecording()
            while (count < frames) {
                val n = rec.read(buf, 0, minOf(buf.size, frames - count))
                if (n <= 0) break
                for (i in 0 until n) {
                    val v = buf[i].toInt()
                    total += v.toDouble() * v
                    peak = maxOf(peak, abs(v))
                    acc += v.toDouble() * v
                    accN++
                }
                count += n
                if (accN >= perWindow) {
                    val rms = sqrt(acc / accN)
                    val db = if (rms > 0) 20 * log10(rms / 32768.0) else -120.0
                    winPeakDb = maxOf(winPeakDb, db)
                    windows.put(JSONObject().put("t_ms", (count * 1000L) / rate).put("dbfs", round1(db)))
                    acc = 0.0; accN = 0
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        if (count == 0) return JSONObject().put("error", "no_audio")

        val rms = sqrt(total / count)
        val dbfs = if (rms > 0) 20 * log10(rms / 32768.0) else -120.0
        // Оценка SPL: калибровки нет, поэтому это ориентир, а не измерение.
        val splEstimate = (dbfs + 90.0).coerceIn(0.0, 120.0)
        val variability = if (windows.length() > 1) winPeakDb - dbfs else 0.0

        return JSONObject()
            .put("duration_s", seconds)
            .put("dbfs", round1(dbfs))
            .put("spl_estimate_db", round1(splEstimate))
            .put("spl_calibrated", false)
            .put("peak_dbfs", round1(if (peak > 0) 20 * log10(peak / 32768.0) else -120.0))
            .put("class", classify(dbfs, variability))
            .put("windows", windows)
            .put("note", "уровень и класс события; расшифровки нет")
    }

    /** Грубая эвристика по уровню и разбросу. Не распознавание речи. */
    private fun classify(dbfs: Double, variability: Double): String = when {
        dbfs < -55 -> "silence"
        dbfs < -40 -> "quiet"
        variability > 12 -> "speech_like"
        variability < 4 && dbfs > -30 -> "steady_noise"
        else -> "sound"
    }

    private fun record(args: OffloadArgs): JSONObject {
        val seconds = (args.get("duration")?.toDoubleOrNull() ?: 10.0).coerceIn(1.0, 60.0)
        val format = (args.get("format") ?: "wav").lowercase()
        if (format != "wav") return JSONObject().put("error", "unsupported_format")
            .put("message", "пока только wav; m4a — через MediaRecorder, добавим отдельно")

        val rate = 16000
        val rec = openRecord(rate) ?: return JSONObject().put("error", "mic_unavailable")
        val dir = File(context.filesDir, "offloads").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val pcm = File(dir, "mic-$stamp.pcm")
        val out = File(dir, "mic-$stamp.wav")
        val frames = (rate * seconds).toInt()
        val buf = ShortArray(1024)
        var written = 0
        try {
            FileOutputStream(pcm).use { fos ->
                @Suppress("MissingPermission") rec.startRecording()
                while (written < frames) {
                    val n = rec.read(buf, 0, minOf(buf.size, frames - written))
                    if (n <= 0) break
                    val bytes = ByteArray(n * 2)
                    for (i in 0 until n) {
                        val v = buf[i].toInt()
                        bytes[i * 2] = (v and 0xFF).toByte()
                        bytes[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                    }
                    fos.write(bytes)
                    written += n
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        writeWavHeader(pcm, out, rate, written)
        pcm.delete()
        return JSONObject().put("ok", true).put("path", out.absolutePath)
            .put("bytes", out.length()).put("seconds", written.toDouble() / rate)
            .put("sample_rate", rate).put("format", "wav")
    }

    private fun writeWavHeader(pcm: File, out: File, rate: Int, samples: Int) {
        val dataLen = samples * 2
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()); header.putInt(36 + dataLen)
        header.put("WAVE".toByteArray()); header.put("fmt ".toByteArray())
        header.putInt(16); header.putShort(1); header.putShort(1)
        header.putInt(rate); header.putInt(rate * 2); header.putShort(2); header.putShort(16)
        header.put("data".toByteArray()); header.putInt(dataLen)
        FileOutputStream(out).use { fos ->
            fos.write(header.array())
            pcm.inputStream().use { it.copyTo(fos) }
        }
    }

    private fun round1(v: Double) = Math.round(v * 10) / 10.0

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private companion object {
        val HELP = """
            android-mic — hearing as a sense, not as surveillance.

              android-mic level [--duration SEC]      dBFS, rough SPL, event class
              android-mic record [--duration SEC] [--format wav]

            level returns silence / quiet / speech_like / steady_noise / sound — a coarse
            heuristic on loudness and variation. No transcription here, ever.
        """.trimIndent()
    }
}
