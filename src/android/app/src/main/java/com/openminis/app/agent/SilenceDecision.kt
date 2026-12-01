package com.openminis.app.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Осознанное молчание.
 *
 * Отличие от маркера `NO_REPLY`: маркер — это «сказать нечего». Здесь агент
 * **решил** не говорить, хотя мог бы: сказал бы лишнее, повторился, или
 * посчитал, что человеку сейчас лучше без слов.
 *
 * Решение живёт до конца хода и снимается автоматически. Причина пишется в
 * закрытый журнал — не в чат. Молчание без причины не принимается: иначе
 * это не выбор, а сбой.
 */
object SilenceDecision {

    private val pending = ConcurrentHashMap<String, String>()
    private var logFile: File? = null

    fun init(context: Context) {
        if (logFile == null) logFile = File(context.filesDir, "silence.log")
    }

    /** Объявить молчание для сессии. Причина обязательна. */
    fun declare(sessionId: String, reason: String): Boolean {
        val r = reason.trim()
        if (r.isEmpty()) return false
        pending[sessionId] = r
        append(JSONObject()
            .put("ts", System.currentTimeMillis())
            .put("session", sessionId)
            .put("reason", r))
        return true
    }

    /** Забрать решение: молчание одноразовое, ход его потребляет. */
    fun consume(sessionId: String): String? = pending.remove(sessionId)

    fun cancel(sessionId: String): Boolean = pending.remove(sessionId) != null

    fun pending(sessionId: String): String? = pending[sessionId]

    fun journal(limit: Int): JSONArray {
        val f = logFile ?: return JSONArray()
        if (!f.exists()) return JSONArray()
        val arr = JSONArray()
        f.readLines().takeLast(limit).forEach { runCatching { arr.put(JSONObject(it)) } }
        return arr
    }

    private fun append(o: JSONObject) {
        val f = logFile ?: return
        runCatching {
            f.appendText(o.toString() + "\n")
            if (f.length() > 256_000) f.writeText(f.readLines().takeLast(300).joinToString("\n") + "\n")
        }
    }
}
