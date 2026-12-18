package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.network.NetworkHttp
import java.io.File
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * [T-potok-cmf] Загрузка модели cmf-decision (~330 МБ) в filesDir/potok.
 * Не в APK: слишком большая; качается по кнопке в настройках Потока, один раз.
 *
 * [T-potok-cmf-v1] 18.12: файл теперь наш, обученный (cortiq-potok-g.cmf,
 * 5 навыков — banking77, clinc150, massive, potok-say, potok-genre), и лежит
 * на Mac mini в tailnet. OkHttp-клиент идёт через [NetworkHttp] (дефолтный
 * тег → локальный entry → tsnet); голый HttpURLConnection шёл мимо и до
 * 100.112.0.81 не дотягивался.
 *
 * Докачка: если .part уже есть — просим Range: bytes=N- и продолжаем с места
 * (при 200 вместо 206 пишем с нуля). Блокирующая функция — звать с IO.
 */
object CmfModelDownloader {

    private const val CHUNK = 128 * 1024

    /** Точный размер cortiq-potok-g.cmf (327 508 612 Б). Им проверяем актуальность. */
    const val MODEL_BYTES = 327_508_612L

    private fun client(): OkHttpClient {
        val base = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
        return NetworkHttp.client(null, base)
    }

    /** Скачать модель. null — успех, иначе человекочитаемая ошибка. */
    fun download(
        context: Context,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
        maxAttempts: Int = 6,
    ): String? {
        val target = CmfDecision.modelFile(context)
        if (target.exists() && target.length() == MODEL_BYTES) return null
        val part = File(target.parentFile, CmfDecision.MODEL_NAME + ".part")
        target.parentFile?.mkdirs()
        // Старая модель другого размера больше не нужна: освободим место сразу,
        // чтобы не держать на диске 300+300 МБ.
        if (target.exists() && target.length() != MODEL_BYTES) {
            runCatching { target.delete() }
        }

        var lastErr: String? = null
        for (attempt in 1..maxAttempts) {
            val res = runCatching { attemptOnce(part, onProgress) }
            if (res.isSuccess && res.getOrNull() == null) {
                if (part.renameTo(target)) return null
                return "не удалось переименовать ${part.name}"
            }
            lastErr = res.fold({ it }, { it.message ?: it.javaClass.simpleName })
            Thread.sleep(1500L)
        }
        return lastErr ?: "не удалось скачать модель"
    }

    /** Одна попытка: докачать .part до конца. null — модель собрана. */
    private fun attemptOnce(part: File, onProgress: (Long, Long) -> Unit): String? {
        val have = if (part.exists()) part.length() else 0L
        val req = Request.Builder()
            .url(CmfDecision.MODEL_URL)
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        client().newCall(req).execute().use { resp ->
            val code = resp.code
            if (code != 200 && code != 206) return "HTTP $code"
            val body = resp.body ?: return "пустой ответ"
            val total = when {
                code == 206 -> have + body.contentLength()
                else -> body.contentLength()   // 200: сервер решил отдать всё
            }
            val append = code == 206
            body.byteStream().use { input ->
                (if (append) part.appendBytes() else part.outputStream()).use { out ->
                    val buf = ByteArray(CHUNK)
                    var done = if (append) have else 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
            val got = part.length()
            if (total > 0 && got < total) return "оборвалось: $got из $total"
            if (got != MODEL_BYTES) return "размер не совпал: $got (ждали $MODEL_BYTES)"
            return null
        }
    }

    private fun File.appendBytes() = java.io.FileOutputStream(this, true)
}
