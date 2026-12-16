package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.util.MinisHostPaths
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * [T-potok-journal] Журнал решений Потока — этап 1 перепроектирования в демона.
 *
 * Одна строка = одно решение: время, вопрос, p, источник, ограничитель,
 * действие, исход. В отличие от [PotokTechLog] (человеческий след для отладки),
 * журнал — машиночитаемый: JSONL, по файлу на сутки, в
 * `/var/minis/shared/lyusya/potok/journal-YYYY-MM-DD.jsonl`.
 *
 * Зачем: без читаемого протокола «почему написала / почему промолчала» любая
 * калибровка (и любой разговор о том, частит ли Поток) — гадание. Строки
 * читаются из песочницы без прослойки через приложение.
 *
 * Формат строки:
 * {"ts":1765800000,"q":"есть ли о чём сказать","p":0.31,"src":"rules",
 *  "limit":"none","action":"nothing","out":"-"}
 *
 * Запись асинхронная, в один поток; любая ошибка глотается и переносится одной
 * строкой в тех-лог — журнал не имеет права уронить тик.
 */
object PotokJournal {

    private const val DIR = "/var/minis/shared/lyusya/potok"
    private const val PREFIX = "journal-"
    private const val SUFFIX = ".jsonl"
    private const val ARCHIVE = "archive"
    private const val KEEP_DAYS = 30L

    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "potok-journal").apply { isDaemon = true }
    }
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    @Volatile private var prunedDay: String? = null

    /** Одно решение. [p] null — когда вероятности нет (чистое «нечего сказать»). */
    data class Entry(
        val ts: Long,
        val question: String,
        val p: Double? = null,
        val source: String = "rules",
        val limiter: String = "none",
        val action: String = "nothing",
        val outcome: String = "-",
    )

    /** JSON-строка без внешних зависимостей: org.json в JVM-тестах — заглушка. */
    fun jsonLine(e: Entry): String {
        val p = e.p?.let { String.format(Locale.US, "%.3f", it) } ?: "null"
        return "{" +
            "\"ts\":${e.ts / 1000L}," +
            "\"q\":\"${esc(e.question)}\"," +
            "\"p\":$p," +
            "\"src\":\"${esc(e.source)}\"," +
            "\"limit\":\"${esc(e.limiter)}\"," +
            "\"action\":\"${esc(e.action)}\"," +
            "\"out\":\"${esc(e.outcome)}\"" +
            "}"
    }

    private fun esc(s: String): String = buildString(s.length + 8) {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append(" ").also { } else append(c)
            }
        }
    }

    fun fileName(day: String): String = PREFIX + day + SUFFIX

    /**
     * Записать решение. Никогда не бросает; сбой уходит строкой в тех-лог.
     * [context] — любой Context, берётся applicationContext.
     */
    fun note(
        context: Context,
        question: String,
        p: Double? = null,
        source: String = "rules",
        limiter: String = "none",
        action: String = "nothing",
        outcome: String = "-",
    ) {
        val app = context.applicationContext
        val e = Entry(System.currentTimeMillis(), question, p, source, limiter, action, outcome)
        val line = jsonLine(e)
        writer.execute {
            runCatching {
                val dir = MinisHostPaths.resolve(app, DIR)
                if (!dir.exists()) dir.mkdirs()
                val day = dayFmt.format(Date(e.ts))
                FileWriter(File(dir, fileName(day)), true).use { w -> w.write(line + "\n") }
                if (prunedDay != day) {
                    prunedDay = day
                    rotate(dir, e.ts)
                }
            }.onFailure {
                PotokTechLog.line(
                    app, "журнал не записан", "",
                    it.javaClass.simpleName + ": " + (it.message ?: ""),
                )
            }
        }
    }

    /** Файлы старше KEEP_DAYS переезжают в archive/ (не удаляем — журнал ценен). */
    private fun rotate(dir: File, now: Long) {
        val cutoff = now - KEEP_DAYS * 24L * 3_600_000L
        val arch = File(dir, ARCHIVE)
        dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }
            ?.forEach { f ->
                val datePart = f.name.removePrefix(PREFIX).removeSuffix(SUFFIX)
                val ms = runCatching { dayFmt.parse(datePart)?.time }.getOrNull() ?: return@forEach
                if (ms < cutoff) runCatching {
                    if (!arch.exists()) arch.mkdirs()
                    f.renameTo(File(arch, f.name))
                }
            }
    }
}
