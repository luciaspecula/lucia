package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.util.MinisHostPaths
import java.io.File
import java.util.Locale
import org.json.JSONObject

/**
 * [T-potok-vneshnee-inbox] Этап 6, v0: после ночного «Внешнего» разложить
 * прочитанное по вкусовому профилю — что «интересно Люсе» (входящие) и что
 * в архив. Профиль — [VneshneeTaste], файлы — рядом с vneshnee/.
 *
 * Читает vneshnee/<дата>.md (его пишет ночная тихая задача), берёт заголовки
 * «### N. …», определяет тему по ключевым словам и пишет
 * vneshnee/vhodyashie-<дата>.md (один раз в день). Сам профиль —
 * vneshnee/taste.json (тема → вес 0..1).
 */
object VneshneeInbox {

    private const val DIR = "/var/minis/shared/lyusya/vneshnee"
    private const val TASTE_FILE = "taste.json"

    data class Item(val title: String, val topic: String?, val p: Double, val interesting: Boolean)

    /** Заголовки из markdown-файла «Внешнего»: строки, начинающиеся с «### ». */
    fun parseTitles(md: String): List<String> = md.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("### ") }
        .map { it.removePrefix("### ").trim() }
        .map { line ->
            // «1. Заголовок — источник» → «Заголовок»
            line.replaceFirst(Regex("^\\d+\\.\\s*"), "").substringBefore(" — ").trim()
        }
        // «Не открылось» проверяем ПОСЛЕ снятия номера — иначе «2. Не открылось» проходит.
        .filter { it.isNotEmpty() && !it.startsWith("Не открылось") }
        .toList()

    /** Разложить заголовки по профилю. Чистая часть, тестируется без Android. */
    fun classify(weights: Map<String, Double>, titles: List<String>): List<Item> =
        titles.map { title ->
            val topic = VneshneeTaste.topicFor(title)
            val p = VneshneeTaste.score(weights, topic)
            Item(title, topic, p, VneshneeTaste.isInteresting(weights, topic))
        }

    /** Текст файла «входящих»: интересное сверху, остальное — в архив. */
    fun render(date: String, items: List<Item>): String = buildString {
        append("# Внешнее — входящие, ").append(date).append("\n\n")
        val inBox = items.filter { it.interesting }
        val archive = items.filter { !it.interesting }
        append("## Входящие (").append(inBox.size).append(")\n")
        if (inBox.isEmpty()) append("_пусто — профиль пока не отдаёт предпочтений_\n") else
            for (i in inBox) {
                append("- ").append(i.title)
                append(" — ").append(i.topic ?: "тема?")
                append(" · p=").append(String.format(Locale.US, "%.2f", i.p)).append("\n")
            }
        append("\n## В архив (").append(archive.size).append(")\n")
        for (i in archive) {
            append("- ").append(i.title)
            append(" — ").append(i.topic ?: "тема?")
            append(" · p=").append(String.format(Locale.US, "%.2f", i.p)).append("\n")
        }
    }

    /** Прочитать профиль из taste.json; нет файла — веса по умолчанию. */
    fun loadTaste(context: Context): Map<String, Double> = runCatching {
        val f = File(MinisHostPaths.resolve(context, DIR), TASTE_FILE)
        if (!f.exists()) return VneshneeTaste.defaultWeights()
        val o = JSONObject(f.readText())
        val out = LinkedHashMap<String, Double>()
        for (k in o.keys()) out[k] = o.optDouble(k, VneshneeTaste.DEFAULT_WEIGHT)
        out.ifEmpty { VneshneeTaste.defaultWeights() }
    }.getOrElse { VneshneeTaste.defaultWeights() }

    fun saveTaste(context: Context, weights: Map<String, Double>) {
        runCatching {
            val dir = MinisHostPaths.resolve(context, DIR)
            dir.mkdirs()
            val o = JSONObject()
            for ((k, v) in weights) o.put(k, v)
            File(dir, TASTE_FILE).writeText(o.toString(2))
        }
    }

    /**
     * Разложить свежий vneshnee-файл за [date] один раз в день. Возвращает
     * true, если файл «входящих» записан сейчас.
     */
    fun processIfNeeded(context: Context, date: String): Boolean = runCatching {
        val dir = MinisHostPaths.resolve(context, DIR)
        val out = File(dir, "vhodyashie-$date.md")
        if (out.exists()) return false
        val src = File(dir, "$date.md")
        if (!src.exists()) return false
        val titles = parseTitles(src.readText())
        if (titles.isEmpty()) return false
        val items = classify(loadTaste(context), titles)
        out.writeText(render(date, items))
        PotokTechLog.line(context, "внешнее: входящие", "", "входящих ${items.count { it.interesting }} из ${items.size}")
        true
    }.getOrDefault(false)
}
