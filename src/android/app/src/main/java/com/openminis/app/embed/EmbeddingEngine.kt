package com.openminis.app.embed

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Handler
import android.os.Looper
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

    /** Пара «модель + токенизатор», которую выберет [engine] для [modelName]. */
    internal fun resolve(modelName: String?): Pair<File, File>? {
        val model = modelName?.let { n -> available().firstOrNull { it.nameWithoutExtension == n } }
            ?: available().firstOrNull() ?: return null
        val tok = File(dir, model.nameWithoutExtension + ".tokenizer.json").takeIf { it.exists() }
            ?: File(dir, "tokenizer.json").takeIf { it.exists() }
            ?: return null
        return model to tok
    }

    /**
     * НОВЫЙ движок, принадлежащий вызывающему: он обязан вызвать close().
     * Контракт не менялся. Для разовых CLI-вызовов (recall/find) это значит
     * «прочитать ONNX заново» — поэтому офлоад-хендлеры используют [withEngine].
     */
    fun engine(modelName: String? = null): EmbeddingEngine? {
        val (model, tok) = resolve(modelName) ?: return null
        return runCatching { OnnxEmbeddingEngine(model, tok) }.getOrNull()
    }

    /**
     * Выполнить [block] с движком из process-level кэша (один на файл модели,
     * закрытие через 5 минут простоя). Модель не найдена или не грузится —
     * block получает null и решает сам, как деградировать (как и с [engine]).
     *
     * Вызывающему НЕ нужно закрывать движок: кэш считает активных
     * пользователей и закрывает сессию только когда их не осталось.
     * Исключение внутри block освобождает движок через finally.
     */
    fun <R> withEngine(modelName: String? = null, block: (EmbeddingEngine?) -> R): R {
        val (model, tok) = resolve(modelName) ?: return block(null)
        val key = "${model.absolutePath}|${model.lastModified()}|${model.length()}" +
            "|${tok.absolutePath}|${tok.lastModified()}|${tok.length()}"
        return EmbeddingEngineCache.withEngine(key, { runCatching { OnnxEmbeddingEngine(model, tok) }.getOrNull() }, block)
    }
}

/**
 * Кэш одной ONNX-сессии на процесс. Зачем: создание OrtSession читает файл
 * модели (сотни мс, пик native-памяти), а `lucia-memory recall` и
 * `android-filesearch index|find` идут отдельными вызовами — без кэша каждый
 * из них платит эту цену заново.
 *
 * Устройство:
 *  - ключ — путь + mtime + размер .onnx и tokenizer.json. Замена файла на диске
 *    или другая модель даёт другой ключ => старая сессия закрывается, векторы
 *    никогда не смешиваются с индексом, посчитанным другой моделью;
 *  - счётчик активных пользователей: close() только когда он нулевой;
 *  - простой: когда последний пользователь ушёл, ставится отложенное закрытие
 *    через [IDLE_CLOSE_MS]; новый вызов снимает задачу;
 *  - если запрошена другая модель, пока эта занята (active > 0), вызов
 *    получает частный движок и закрывает его сам — кэш не блокирует никого.
 *
 * Потокобезопасность: все переходы состояния под [lock]; создание сессии тоже
 * под [lock], чтобы два одновременных первых вызова не загрузили модель дважды;
 * close() всегда вне [lock].
 */
internal object EmbeddingEngineCache {

    private const val IDLE_CLOSE_MS = 5 * 60 * 1000L

    private class Slot(val key: String, val engine: EmbeddingEngine, var active: Int = 0)

    private val lock = Object()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var slot: Slot? = null
    private var idleTask: Runnable? = null

    fun <R> withEngine(
        key: String,
        create: () -> EmbeddingEngine?,
        block: (EmbeddingEngine?) -> R,
    ): R {
        var privateEngine: EmbeddingEngine? = null
        var shared: EmbeddingEngine? = null
        synchronized(lock) {
            val s = slot
            when {
                s != null && s.key == key -> s.active++
                s == null || s.active == 0 -> {
                    // Никто не держит старую сессию — выкидываем её сразу.
                    retireLocked()
                    val e = create()
                    if (e != null) { slot = Slot(key, e, active = 1); shared = e } else shared = null
                }
                else -> {
                    // Другая модель занята: не ждём и не выкидываем её.
                    privateEngine = create()
                    shared = privateEngine
                }
            }
        }
        try {
            return block(shared)
        } finally {
            if (privateEngine != null) {
                privateEngine.close()
            } else {
                synchronized(lock) {
                    val s = slot
                    if (s != null && s.key == key) {
                        s.active--
                        if (s.active <= 0) scheduleIdleCloseLocked(s)
                    }
                }
            }
        }
    }

    private fun scheduleIdleCloseLocked(s: Slot) {
        idleTask?.let { main.removeCallbacks(it) }
        val task = Runnable {
            val gone = synchronized(lock) {
                if (slot !== s) null else { slot = null; idleTask = null; s.engine }
            }
            gone?.close()
        }
        idleTask = task
        main.postDelayed(task, IDLE_CLOSE_MS)
    }

    /** Освободить кэшированную сессию, если её никто не использует. */
    fun closeIdle() {
        val gone = synchronized(lock) {
            if (slot?.active != 0) null else retireLocked()
        }
        gone?.close()
    }

    /** Вызывается только под [lock]. Возвращает сессию, которую надо закрыть снаружи. */
    private fun retireLocked(): EmbeddingEngine? {
        idleTask?.let { main.removeCallbacks(it); idleTask = null }
        val old = slot
        slot = null
        return old?.engine
    }
}
