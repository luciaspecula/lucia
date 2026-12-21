package com.openminis.app.agent.potok

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * [T-potok-cmf] Этап 4.1: System One v1 на локальной модели cmf-decision
 * (infosave/cmf-decision, Cortiq 0.9.50, Apache-2.0).
 *
 * Бинарник `cortiq` собран под Android arm64 (NDK 27) и лежит в APK как
 * `jniLibs/arm64-v8a/libcortiq.so` — Android распаковывает его в
 * nativeLibraryDir, откуда исполнять разрешено. Модель `cortiq-decision.cmf`
 * (~290 МБ) в APK не влезает и скачивается по кнопке в настройках Потока.
 *
 * Вызов один: `cortiq decide <model> --skill <id> -p "<текст>" --json` →
 * JSON {answers:{<q>:{choice, confidence}}, cmf:{questions:{<q>:{action}}}}.
 * При недоступности модели/бинарника вызывающий код обязан откатиться на
 * правила v0 (SystemOne.probe) — этот класс никогда не бросает.
 */
object CmfDecision {

    /** Имя в jniLibs: Android не исполняет файлы без префикса lib и суффикса .so. */
    const val BINARY_NAME = "libcortiq.so"
    const val MODEL_NAME = "cortiq-decision.cmf"
    /**
     * [T-potok-cmf-v1] URL нашей модели (cortiq-potok-g.cmf, 5 навыков) —
     * раздаётся с Mac mini в tailnet (tools/potok-say/serve_model.py).
     * Приложение качает её через локальный entry (NetworkHttp), см. загрузчик.
     */
    const val MODEL_URL = "http://<mac-tailnet-ip>:8765/cortiq-potok-g.cmf"
    /** Необязательный override адреса модели (Settings → Environment): POTOK_MODEL_URL. */
    const val MODEL_URL_ENV = "POTOK_MODEL_URL"

    fun modelUrl(context: Context): String =
        runCatching {
            com.openminis.app.data.repository.EnvVarRepository(context.applicationContext)
                .allAsDict()[MODEL_URL_ENV]
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: MODEL_URL

    /** Ответ System One: метка, её уверенность и действие гейта. */
    data class Verdict(
        val label: String,
        val confidence: Double,
        val action: String,   // local | oracle | cache | abstain
        /** [T-potok-cmf-v1] Распределение по меткам (say/silent/wait) — из answers.<q>.probabilities. */
        val probabilities: Map<String, Double> = emptyMap(),
    )

    fun binary(context: Context): File? = runCatching {
        val f = File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)
        if (f.exists() && f.canExecute()) f else null
    }.getOrNull()

    fun dir(context: Context): File = File(context.filesDir, "potok").apply { mkdirs() }

    fun modelFile(context: Context): File = File(dir(context), MODEL_NAME)

    /** Бинарник и модель на месте — можно спрашивать. */
    fun isAvailable(context: Context): Boolean =
        binary(context) != null && modelFile(context).exists()

    /**
     * Спросить модель. [skill] — id навыка (например "potok-say"), [text] —
     * формулировка ситуации. Возвращает null при любой проблеме (нет
     * бинарника/модели, таймаут, ненулевой код, неразобранный JSON) — тогда
     * решают правила.
     */
    fun decide(
        context: Context,
        skill: String,
        text: String,
        timeoutMs: Long = 15_000L,
    ): Verdict? = runCatching {
        val bin = binary(context) ?: return null
        val model = modelFile(context)
        if (!model.exists()) return null
        val cmd = listOf(
            bin.absolutePath, "decide", model.absolutePath,
            "--skill", skill, "-p", text, "--json",
        )
        val proc = ProcessBuilder(cmd)
            .redirectErrorStream(false)
            .directory(dir(context))
            .start()
        val out = StringBuilder()
        val reader = Thread {
            runCatching { proc.inputStream.bufferedReader().use { r -> out.append(r.readText()) } }
        }.apply { isDaemon = true; start() }
        val finished = proc.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return null
        }
        reader.join(2_000L)
        if (proc.exitValue() != 0) return null
        val json = JSONObject(out.toString())
        val answers = json.optJSONObject("answers") ?: return null
        val firstKey = answers.keys().asSequence().firstOrNull() ?: return null
        val ans = answers.optJSONObject(firstKey) ?: return null
        val label = ans.optString("choice", "").ifEmpty { return null }
        val confidence = ans.optDouble("confidence", 0.0)
        val probs = HashMap<String, Double>()
        ans.optJSONObject("probabilities")?.let { pj ->
            for (k in pj.keys()) probs[k] = pj.optDouble(k, 0.0)
        }
        val action = json.optJSONObject("cmf")?.optJSONObject("questions")
            ?.optJSONObject(firstKey)?.optString("action", "") ?: ""
        Verdict(label, confidence, action, probs)
    }.getOrNull()
}
