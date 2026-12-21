package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.download.FileDownload
import java.io.File

/**
 * [T-potok-cmf] Загрузка модели cmf-decision (~330 МБ) в filesDir/potok.
 * Не в APK: слишком большая; качается по кнопке в настройках Потока, один раз.
 *
 * [T-potok-cmf-v1] 18.12: файл теперь наш, обученный (cortiq-potok-g.cmf,
 * 5 навыков — banking77, clinc150, massive, potok-say, potok-genre), и лежит
 * на Mac mini в tailnet (tools/potok-say/serve_model.py → tailscale serve --tcp).
 *
 * [T-internal-downloads] Сам механизм (Range-докачка, 416, sha256, маршрут
 * через NetworkHttp) — в общем [FileDownload]; здесь только адрес, размер и хеш.
 */
object CmfModelDownloader {

    /** Точный размер cortiq-potok-g.cmf (327 508 612 Б). Им проверяем актуальность. */
    const val MODEL_BYTES = 327_508_612L

    /** sha256 cortiq-potok-g.cmf (проверка целостности после склейки). */
    const val MODEL_SHA256 = "318d29832a0e16063953b5f4e4e6b255c7b60978cf933f367b165000d0983721"

    /** Скачать модель. null — успех, иначе человекочитаемая ошибка. */
    fun download(
        context: Context,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
        maxAttempts: Int = 6,
    ): String? {
        val target = CmfDecision.modelFile(context)
        if (target.exists() && target.length() == MODEL_BYTES) return null
        // Старая модель другого размера больше не нужна: освободим место сразу.
        if (target.exists() && target.length() != MODEL_BYTES) {
            runCatching { File(target.absolutePath).delete() }
        }
        return FileDownload.fetch(
            FileDownload.Spec(
                url = CmfDecision.modelUrl(context),
                dest = target,
                expectedBytes = MODEL_BYTES,
                expectedSha256 = MODEL_SHA256,
                maxAttempts = maxAttempts,
            ),
            onProgress,
        )
    }
}
