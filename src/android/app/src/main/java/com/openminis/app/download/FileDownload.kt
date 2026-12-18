package com.openminis.app.download

import com.openminis.app.network.NetworkHttp
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * [T-internal-downloads] Один модуль для внутренних закачек моделей: CMF
 * (cortiq), эмбеддинги (rubert-tiny2), голоса Piper. До него каждый качал
 * по-своему: CMF — HttpURLConnection с Range, эмбеддинги — HttpURLConnection
 * без докачки, Piper — свой OkHttp-цикл. У всех трёх не было одного и того же:
 * маршрута через [NetworkHttp] (tailnet / прокси), проверки целостности и
 * единого поведения при обрыве.
 *
 * Контракт [fetch]:
 *  - качает во `<dest>.part` и переименовывает в [Spec.dest] только после
 *    проверки размера и (если задан) sha256;
 *  - [Spec.resume] — докачка через Range с места оборвавшегося .part;
 *    «.part больше файла» или ответ 416 → .part сбрасывается, качаем с нуля;
 *  - [OkHttpClient] собирается с `retryOnConnectionFailure(false)`: тихий
 *    повтор запроса OkHttp при обрыве мог дописать тело второй раз и раздуть
 *    .part (так вышло с CMF: 397 МБ вместо 327.5 → 416 по кругу);
 *  - null — успех, иначе человекочитаемая ошибка. Блокирующая — звать с IO.
 */
object FileDownload {

    private const val CHUNK = 128 * 1024
    private const val RETRY_PAUSE_MS = 1500L

    data class Spec(
        val url: String,
        /** Куда положить готовый файл. Временный — `<dest>.part` рядом. */
        val dest: File,
        /** Ожидаемый точный размер; null — верим Content-Length. */
        val expectedBytes: Long? = null,
        /** Ожидаемый sha256 (hex, регистр не важен); null — не проверять. */
        val expectedSha256: String? = null,
        /** Докачка через Range. false — всегда с нуля. */
        val resume: Boolean = true,
        val maxAttempts: Int = 4,
        /** Тег маршрута для [NetworkHttp] («llm», «default»…); null → default. */
        val tag: String? = null,
        /** Для тестов: подменить клиент (тогда NetworkHttp не трогаем). */
        val clientFactory: (() -> OkHttpClient)? = null,
    )

    fun partOf(dest: File): File = File(dest.parentFile, dest.name + ".part")

    private fun buildClient(spec: Spec): OkHttpClient {
        val base = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        return NetworkHttp.client(spec.tag, base)
    }

    /** Скачать один файл. null — успех. */
    fun fetch(spec: Spec, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }): String? {
        val dest = spec.dest
        val part = partOf(dest)
        dest.parentFile?.mkdirs()

        if (dest.exists() && spec.expectedBytes != null && dest.length() == spec.expectedBytes) return null

        if (!spec.resume) runCatching { part.delete() }
        if (part.exists() && spec.expectedBytes != null && part.length() > spec.expectedBytes) {
            runCatching { part.delete() }
        }

        var lastErr: String? = null
        for (attempt in 1..spec.maxAttempts) {
            if (attempt > 1) runCatching { Thread.sleep(RETRY_PAUSE_MS) }
            val res = runCatching { attemptOnce(spec, part, onProgress) }
            if (res.isSuccess && res.getOrNull() == null) {
                if (dest.exists()) runCatching { dest.delete() }
                if (part.renameTo(dest)) return null
                return "не удалось переименовать ${part.name}"
            }
            lastErr = res.fold({ it }, { it.message ?: it.javaClass.simpleName })
        }
        return lastErr ?: "не удалось скачать ${dest.name}"
    }

    private fun attemptOnce(spec: Spec, part: File, onProgress: (Long, Long) -> Unit): String? {
        val have = if (spec.resume && part.exists()) part.length() else 0L
        val client = spec.clientFactory?.invoke() ?: buildClient(spec)
        val req = Request.Builder()
            .url(spec.url)
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        client.newCall(req).execute().use { resp ->
            val code = resp.code
            if (code == 416) {
                runCatching { part.delete() }
                return "HTTP 416 — .part сброшен"
            }
            if (code != 200 && code != 206) return "HTTP $code"
            val body = resp.body ?: return "пустой ответ"
            val total = when {
                code == 206 -> have + body.contentLength()
                else -> body.contentLength()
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
                        onProgress(done, if (total > 0) total else 0L)
                    }
                }
            }
            val got = part.length()
            val want = spec.expectedBytes
            if (want != null) {
                if (got != want) {
                    runCatching { part.delete() }
                    return "размер не совпал: $got (ждали $want)"
                }
            } else if (total > 0 && got != total) {
                return "оборвалось: $got из $total"
            }
            val sha = spec.expectedSha256
            if (sha != null) {
                val gotSha = runCatching { sha256(part) }.getOrNull()
                if (!gotSha.equals(sha, ignoreCase = true)) {
                    runCatching { part.delete() }
                    return "sha256 не сошёлся: $gotSha"
                }
            }
            return null
        }
    }

    private fun File.appendBytes() = java.io.FileOutputStream(this, true)

    internal fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(CHUNK)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
