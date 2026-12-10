package com.openminis.app.speech

import android.content.Context
import com.openminis.app.logging.AppLogger
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * [T-lucia-voice-8.5] On-demand download of Piper RU voices (multi-voice).
 *
 * Models are deliberately NOT bundled in the APK. The user picks a voice in
 * Settings › Voice and taps «Скачать»; we fetch the official sherpa-onnx
 * model archive once, extract ONLY the files inference needs and keep them
 * in filesDir/piper-voices/<voiceId>/. Everything after that is offline.
 *
 * Archive layout (tar.bz2), same for every voice:
 *   vits-piper-<voiceId>/<voiceId>.onnx        (~63 MB)
 *   vits-piper-<voiceId>/<voiceId>.onnx.json   (metadata)
 *   vits-piper-<voiceId>/tokens.txt            (phoneme ids)
 *   vits-piper-<voiceId>/espeak-ng-data/…      (SKIPPED — the phonemizer
 *       AAR already ships espeak-ng-data in assets)
 *
 * Download state is tracked PER VOICE in [states] (absent key = Idle).
 */
object PiperModelManager {

    private const val TAG = "PiperModelManager"

    /** A selectable Piper voice from the official sherpa-onnx release. */
    data class PiperVoice(
        /** Stable id, e.g. "ru_RU-irina-medium"; also the on-disk dir name. */
        val id: String,
        /** true = female voice, false = male (shown in the picker). */
        val female: Boolean,
        /** Approximate archive size in MB, shown before the download. */
        val approxMb: Int,
    )

    /** Default keeps pre-multi-voice installs working (irina dir reuse). */
    const val DEFAULT_VOICE_ID = "ru_RU-irina-medium"

    /** Backwards-compatible alias used by older call sites. */
    const val VOICE_ID = DEFAULT_VOICE_ID

    const val TOKENS_FILE = "tokens.txt"

    /** The catalog offered in Settings › Voice (all ru_RU, medium). */
    val VOICES: List<PiperVoice> = listOf(
        PiperVoice("ru_RU-irina-medium", female = true, approxMb = 64),
        PiperVoice("ru_RU-denis-medium", female = false, approxMb = 64),
        PiperVoice("ru_RU-dmitri-medium", female = false, approxMb = 64),
        PiperVoice("ru_RU-ruslan-medium", female = false, approxMb = 64),
    )

    fun voiceById(id: String?): PiperVoice? = VOICES.firstOrNull { it.id == id }

    /** Unknown/blank ids fall back to the default so old prefs stay valid. */
    fun normalize(id: String?): String =
        voiceById(id)?.id ?: DEFAULT_VOICE_ID

    private fun archiveUrl(voiceId: String): String =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
            "vits-piper-$voiceId.tar.bz2"

    sealed interface State {
        /** No download in flight; check [isReady] for on-disk presence. */
        data object Idle : State
        data class Downloading(val percent: Int) : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    /** Per-voice download state; a missing key means [State.Idle]. */
    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states

    fun stateFor(voiceId: String): State = _states.value[voiceId] ?: State.Idle

    private fun setState(voiceId: String, s: State) {
        _states.update { it + (voiceId to s) }
    }

    /** Root dir of a voice: filesDir/piper-voices/<voiceId>/. */
    fun voiceDir(context: Context, voiceId: String = DEFAULT_VOICE_ID): File =
        File(context.applicationContext.filesDir, "piper-voices/$voiceId")

    /** Alias kept for callers that want the model root of a voice. */
    fun path(context: Context, voiceId: String): File = voiceDir(context, voiceId)

    fun modelFile(context: Context, voiceId: String = DEFAULT_VOICE_ID): File =
        File(voiceDir(context, voiceId), "$voiceId.onnx")

    fun tokensFile(context: Context, voiceId: String = DEFAULT_VOICE_ID): File =
        File(voiceDir(context, voiceId), TOKENS_FILE)

    /** True when both inference files are on disk (download completed). */
    fun isReady(context: Context, voiceId: String = DEFAULT_VOICE_ID): Boolean =
        modelFile(context, voiceId).length() > 0 && tokensFile(context, voiceId).length() > 0

    /** Backwards-compatible alias. */
    fun isInstalled(context: Context, voiceId: String = DEFAULT_VOICE_ID): Boolean =
        isReady(context, voiceId)

    /**
     * Download + extract [voiceId]. Idempotent: a no-op when already
     * installed or a download of THIS voice is running (other voices may
     * download in parallel). Never throws — failures land in [states] as
     * [State.Failed] with a human-readable message.
     */
    suspend fun download(context: Context, voiceId: String = DEFAULT_VOICE_ID) = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        if (isReady(ctx, voiceId)) {
            setState(voiceId, State.Ready)
            return@withContext
        }
        synchronized(this) {
            if (stateFor(voiceId) is State.Downloading) return@withContext
            setState(voiceId, State.Downloading(0))
        }
        val tmpArchive = File(ctx.cacheDir, "piper-$voiceId.tar.bz2.part")
        val staging = File(ctx.filesDir, "piper-voices/.staging-$voiceId")
        try {
            downloadArchive(voiceId, tmpArchive)
            setState(voiceId, State.Downloading(100)) // extraction phase
            staging.deleteRecursively()
            staging.mkdirs()
            extractModel(voiceId, tmpArchive, staging)
            val target = voiceDir(ctx, voiceId)
            target.deleteRecursively()
            if (!staging.renameTo(target)) {
                throw IOException("cannot move model into ${target.absolutePath}")
            }
            AppLogger.info(TAG, "piper voice $voiceId installed at ${target.absolutePath}")
            setState(voiceId, State.Ready)
        } catch (t: Throwable) {
            AppLogger.error(TAG, "piper model $voiceId download failed: ${t.message ?: t.javaClass.simpleName}")
            staging.deleteRecursively()
            setState(voiceId, State.Failed(t.message ?: t.javaClass.simpleName))
        } finally {
            tmpArchive.delete()
        }
    }

    private fun downloadArchive(voiceId: String, dest: File) {
        val client = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        val request = Request.Builder().url(archiveUrl(voiceId)).build()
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
                            setState(voiceId, State.Downloading(p))
                        }
                    }
                }
            }
            if (dest.length() < 1_000_000) throw IOException("archive too small: ${dest.length()} bytes")
        }
    }

    /** Pull only <voiceId>.onnx / .onnx.json / tokens.txt out of the tar.bz2. */
    private fun extractModel(voiceId: String, archive: File, destDir: File) {
        val modelFileName = "$voiceId.onnx"
        var gotModel = false
        var gotTokens = false
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                if (!entry.isFile) continue
                val name = entry.name.substringAfterLast('/')
                val wanted = name == modelFileName || name == TOKENS_FILE ||
                    name.endsWith(".onnx.json")
                if (!wanted) continue // skip espeak-ng-data & scripts
                val out = File(destDir, name)
                out.outputStream().use { tar.copyTo(it) }
                if (name == modelFileName) gotModel = true
                if (name == TOKENS_FILE) gotTokens = true
            }
        }
        if (!gotModel || !gotTokens) {
            throw IOException("archive is missing $modelFileName or tokens.txt")
        }
    }
}
