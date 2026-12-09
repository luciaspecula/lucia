package com.openminis.app.embed

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * [T-lucia-conv-memory] Delivery of the embedding model. The model is NOT
 * bundled (see EmbeddingEngine): this fetches the preset Russian-compatible
 * WordPiece model (rubert-tiny2, ~120 MB fp32) into filesDir/embeddings.
 * Plain HttpURLConnection — no new dependency; HF resolve→CDN redirects are
 * same-protocol and followed automatically.
 *
 * The preset is chosen for the tokenizer we actually ship: SimpleWordPieceTokenizer
 * reads model.vocab from tokenizer.json (BERT-style WordPiece, lower-cased).
 * rubert-tiny2 is exactly that vocab and handles Russian + English; the
 * multilingual MiniLM exports use XLM-R Unigram and would parse to an empty
 * vocab — do not "upgrade" to them without porting the tokenizer first.
 */
object EmbeddingModelDownloader {
    const val PRESET_NAME = "rubert-tiny2"
    private const val MODEL_URL =
        "https://huggingface.co/Vuy/rubert-tiny2-onnx/resolve/main/model_optimized.onnx"
    private const val TOK_URL =
        "https://huggingface.co/Vuy/rubert-tiny2-onnx/resolve/main/tokenizer.json"

    /** Returns null on success, a human-readable error otherwise. Blocking — call on IO. */
    fun download(context: Context, onProgress: (Long, Long) -> Unit): String? {
        val dir = Embeddings(context).dir
        val tmpModel = File(dir, "$PRESET_NAME.onnx.part")
        val tmpTok = File(dir, "$PRESET_NAME.tokenizer.json.part")
        return try {
            fetch(TOK_URL, tmpTok) { _, _ -> }
            fetch(MODEL_URL, tmpModel, onProgress)
            val model = File(dir, "$PRESET_NAME.onnx")
            val tok = File(dir, "$PRESET_NAME.tokenizer.json")
            if (!tmpModel.renameTo(model) || !tmpTok.renameTo(tok)) {
                tmpModel.delete(); tmpTok.delete()
                return "не удалось положить файлы в ${dir.absolutePath}"
            }
            // Sanity: the engine must construct AND produce a vector — an
            // export with pooled output instead of last_hidden_state would
            // construct fine and fail later, silently, inside index().
            val e = Embeddings(context).engine(PRESET_NAME)
            val vec = e?.let { runCatching { it.embed(listOf("проверка памяти")).first() }.getOrNull() }
            e?.close()
            if (e == null || vec == null || vec.isEmpty()) {
                model.delete(); tok.delete()
                "модель скачана, но не совместима с движком (ONNX/токенизатор)"
            } else null
        } catch (e: Exception) {
            tmpModel.delete(); tmpTok.delete()
            "ошибка загрузки: ${e.message}"
        }
    }

    private fun fetch(url: String, to: File, onProgress: (Long, Long) -> Unit) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 30_000
        conn.readTimeout = 60_000
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode} для $url")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
        } finally { conn.disconnect() }
    }
}