package com.openminis.app.embed

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.io.File
import java.nio.LongBuffer

/**
 * Локальные эмбеддинги. Модель НЕ входит в сборку.
 *
 * Кладётся файлом в filesDir/embeddings/<name>.onnx (+ tokenizer.json),
 * путь и имя выбираются в настройках. Пока модели нет — честный no_model,
 * а не подделка векторов.
 *
 * Зачем это агенту: поиск по смыслу в памяти и архиве (сейчас там только
 * подстрочный поиск), сравнение дней, отбор следов для снов не случайно,
 * а по близости. Всё считается на устройстве, наружу ничего не уходит.
 */
interface EmbeddingEngine {
    val name: String
    val dim: Int
    fun embed(texts: List<String>): List<FloatArray>
    fun close()
}

class OnnxEmbeddingEngine(
    private val modelFile: File,
    private val tokenizerFile: File,
    private val maxLen: Int = 256,
) : EmbeddingEngine {

    override val name = modelFile.nameWithoutExtension
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(modelFile.absolutePath, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(2)
    })
    private val tokenizer = SimpleWordPieceTokenizer(tokenizerFile)
    override val dim: Int = tokenizer.hiddenSizeHint

    override fun embed(texts: List<String>): List<FloatArray> = texts.map { text ->
        val ids = tokenizer.encode(text, maxLen)
        val shape = longArrayOf(1, ids.size.toLong())
        val buf = LongBuffer.wrap(ids)
        val input = OnnxTensor.createTensor(env, buf, shape)
        val mask = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1L }), shape)
        val types = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 0L }), shape)
        input.use { m -> mask.use { a -> types.use { t ->
            val out = session.run(mapOf("input_ids" to input, "attention_mask" to mask, "token_type_ids" to types))
            out.use {
                @Suppress("UNCHECKED_CAST")
                val raw = (it[0].value as Array<Array<FloatArray>>)[0]
                meanPool(raw, ids.size).also { v -> l2(v) }
            }
        } } }
    }

    private fun meanPool(tokens: Array<FloatArray>, n: Int): FloatArray {
        val d = tokens[0].size
        val out = FloatArray(d)
        for (i in 0 until n) for (j in 0 until d) out[j] += tokens[i][j]
        for (j in 0 until d) out[j] /= n.toFloat()
        return out
    }

    private fun l2(v: FloatArray) {
        var s = 0f
        v.forEach { s += it * it }
        val n = kotlin.math.sqrt(s)
        if (n > 0f) for (i in v.indices) v[i] /= n
    }

    override fun close() { runCatching { session.close() } }
}

/** Менеджер: где лежит модель, есть ли она, что умеет. */
class Embeddings(private val context: Context) {

    val dir: File get() = File(context.filesDir, "embeddings").apply { mkdirs() }

    fun available(): List<File> = dir.listFiles { f -> f.extension == "onnx" }?.sortedBy { it.name } ?: emptyList()

    fun status(): JSONObject {
        val models = available()
        return JSONObject()
            .put("dir", dir.absolutePath)
            .put("models", org.json.JSONArray().apply { models.forEach { put(it.name) } })
            .put("ready", models.isNotEmpty())
            .put("bundled", false)
            .put("note", if (models.isEmpty())
                "no_model: положи .onnx и tokenizer.json в каталог; в сборку модель не входит"
                else "модель на месте")
    }

    fun engine(modelName: String? = null): EmbeddingEngine? {
        val model = modelName?.let { n -> available().firstOrNull { it.nameWithoutExtension == n } }
            ?: available().firstOrNull() ?: return null
        val tok = File(dir, model.nameWithoutExtension + ".tokenizer.json").takeIf { it.exists() }
            ?: File(dir, "tokenizer.json").takeIf { it.exists() }
            ?: return null
        return runCatching { OnnxEmbeddingEngine(model, tok) }.getOrNull()
    }
}
