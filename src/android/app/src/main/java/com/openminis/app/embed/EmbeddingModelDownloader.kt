package com.openminis.app.embed

import android.content.Context
import com.openminis.app.download.FileDownload
import java.io.File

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
        val model = File(dir, "$PRESET_NAME.onnx")
        val tok = File(dir, "$PRESET_NAME.tokenizer.json")
        return try {
            // [T-internal-downloads] Общий загрузчик: Range-докачка, проверка
            // полноты по Content-Length, маршрут через NetworkHttp. Имена .part
            // те же, что были ("rubert-tiny2.onnx.part").
            FileDownload.fetch(FileDownload.Spec(url = TOK_URL, dest = tok), { _, _ -> })
                ?.let { return "ошибка загрузки токенизатора: $it" }
            FileDownload.fetch(FileDownload.Spec(url = MODEL_URL, dest = model), onProgress)
                ?.let { return "ошибка загрузки модели: $it" }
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
            "ошибка загрузки: ${e.message}"
        }
    }
}