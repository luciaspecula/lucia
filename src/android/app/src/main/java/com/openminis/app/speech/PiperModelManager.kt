package com.openminis.app.speech

import android.content.Context
import com.openminis.app.logging.AppLogger
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * [T-lucia-voice-8.5] Wave 8.5 — on-demand download of the Piper RU voice.
 *
 * The 63 MB model is deliberately NOT bundled in the APK. The user taps
 * «Скачать модель» in Settings › Voice (or the first piper speak explains
 * that the model is missing); we then fetch the official sherpa-onnx model
 * archive once, extract ONLY the files inference needs and keep them in
 * filesDir/piper-voices/<voice>/. Everything after the download is offline.
 *
 * Archive layout (tar.bz2):
 *   vits-piper-ru_RU-irina-medium/ru_RU-irina-medium.onnx      (~63 MB)
 *   vits-piper-ru_RU-irina-medium/ru_RU-irina-medium.onnx.json (metadata)
 *   vits-piper-ru_RU-irina-medium/tokens.txt                   (phoneme ids)
 *   vits-piper-ru_RU-irina-medium/espeak-ng-data/…             (SKIPPED —
 *       the phonemizer AAR already ships espeak-ng-data in assets)
 */
object PiperModelManager {

    private const val TAG = "PiperModelManager"

    /** Stable voice id used in VoiceSettings.voiceId and the settings picker. */
    const val VOICE_ID = "ru_RU-irina-medium"

    const val MODEL_FILE = "ru_RU-irina-medium.onnx"
    const val TOKENS_FILE = "tokens.txt"

    /** Official sherpa-onnx model release asset (same bytes as HF csukuangfj). */
    private const val ARCHIVE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
            "vits-piper-ru_RU-irina-medium.tar.bz2"

    /** Approximate archive size, shown in the UI before the download starts. */
    const val APPROX_DOWNLOAD_MB = 64

    sealed interface State {
        /** No download in flight; check [isInstalled] for on-disk presence. */
        data object Idle : State
        data class Downloading(val percent: Int) : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    fun voiceDir(context: Context): File =
        File(context.applicationContext.filesDir, "piper-voices/$VOICE_ID")

    fun modelFile(context: Context): File = File(voiceDir(context), MODEL_FILE)

    fun tokensFile(context: Context): File = File(voiceDir(context), TOKENS_FILE)

    /** True when both inference files are on disk (download completed). */
    fun isInstalled(context: Context): Boolean =
        modelFile(context).length() > 0 && tokensFile(context).length() > 0

    /**
     * Download + extract the voice. Idempotent: a no-op when already
     * installed or a download is running. Never throws — failures land in
     * [state] as [State.Failed] with a human-readable message.
     */
    suspend fun download(context: Context) = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        if (isInstalled(ctx)) {
            _state.value = State.Ready
            return@withContext
        }
        if (_state.value is State.Downloading) return@withContext
        _state.value = State.Downloading(0)
        val tmpArchive = File(ctx.cacheDir, "piper-model.tar.bz2.part")
        val staging = File(ctx.filesDir, "piper-voices/.staging-$VOICE_ID")
        try {
            downloadArchive(tmpArchive)
            _state.value = State.Downloading(100) // extraction phase
            staging.deleteRecursively()
            staging.mkdirs()
            extractModel(tmpArchive, staging)
            val target = voiceDir(ctx)
            target.deleteRecursively()
            if (!staging.renameTo(target)) {
                throw IOException("cannot move model into ${target.absolutePath}")
            }
            AppLogger.info(TAG, "piper voice $VOICE_ID installed at ${target.absolutePath}")
            _state.value = State.Ready
        } catch (t: Throwable) {
            AppLogger.error(TAG, "piper model download failed: ${t.message ?: t.javaClass.simpleName}")
            staging.deleteRecursively()
            _state.value = State.Failed(t.message ?: t.javaClass.simpleName)
        } finally {
            tmpArchive.delete()
        }
    }

    private fun downloadArchive(dest: File) {
        val client = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        val request = Request.Builder().url(ARCHIVE_URL).build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} for model archive")
            val body = resp.body ?: throw IOException("empty response body")
            val total = body.contentLength().takeIf { it > 0 } ?: 67_153_308L
            var read = 0L
            var lastPercent = -1
            body.byteStream().use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        val p = ((read * 100) / total).toInt().coerceIn(0, 99)
                        if (p != lastPercent) {
                            lastPercent = p
                            _state.value = State.Downloading(p)
                        }
                    }
                }
            }
            if (dest.length() < 1_000_000) throw IOException("archive too small: ${dest.length()} bytes")
        }
    }

    /** Pull only .onnx / .onnx.json / tokens.txt out of the tar.bz2. */
    private fun extractModel(archive: File, destDir: File) {
        var gotModel = false
        var gotTokens = false
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                if (!entry.isFile) continue
                val name = entry.name.substringAfterLast('/')
                val wanted = name == MODEL_FILE || name == TOKENS_FILE ||
                    name.endsWith(".onnx.json")
                if (!wanted) continue // skip espeak-ng-data & scripts
                val out = File(destDir, name)
                out.outputStream().use { tar.copyTo(it) }
                if (name == MODEL_FILE) gotModel = true
                if (name == TOKENS_FILE) gotTokens = true
            }
        }
        if (!gotModel || !gotTokens) {
            throw IOException("archive is missing model.onnx or tokens.txt")
        }
    }
}