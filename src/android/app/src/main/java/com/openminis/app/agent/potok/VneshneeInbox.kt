package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.util.MinisHostPaths
import java.io.File
import java.util.Locale
import org.json.JSONObject

/**
 * [T-potok-vneshnee-inbox] Этап 6: после ночного «Внешнего» разложить
 * прочитанное по вкусовому профилю — что «интересно Люсе» (входящие) и что
 * в архив.
 *
 * v0: профиль + раскладка. v1 (17.12):
 *   - из блока статьи достаются ссылка и строка «Для меня: …» — это уже мой
 *     собственный отклик, написанный ночью;
 *   - для «входящей» темы с откликом пишется артефакт-заметка
 *     (vneshnee/artifacts/<дата>-<тема>.md) — «без артефакта — не интерес»;
 *   - автосигналы поведения: артефакт создан → KEPT теме, статья ушла в архив
 *     → IGNORED. Вес профиля двигается сам, без ручной правки taste.json.
 *
 * Файлы рядом с vneshnee/: vhodyashie-<дата>.md, taste.json, artifacts/.
 */
object VneshneeInbox {

    private const val DIR = "/var/minis/shared/lyusya/vneshnee"
    private const val TASTE_FILE = "taste.json"
    private const val ARTIFACTS = "artifacts"

    data class Item(
        val title: String,
        val topic: String?,
        val p: Double,
        val interesting: Boolean,
        val url: String?,
        val forMe: String?,
    )

    private val NUM = Regex("^\\d+\\.\\s*")

    /** Блоки статей из markdown «Внешнего»: «### N. Заголовок — источник» … «Для меня: …». */
    fun parseItems(md: String): List<Item> {
        val out = ArrayList<Item>()
        var block = ArrayList<String>()
        fun flush() {
            if (block.isEmpty()) return
            val head = block.first().removePrefix("### ").trim()
                .replaceFirst(NUM, "").trim()
            val title = head.substringBefore(" — ").trim()
            if (title.isNotEmpty() && !title.startsWith("Не открылось")) {
                val url = block.drop(1).firstOrNull { it.startsWith("http") }?.trim()
                val forMe = block.drop(1).firstOrNull { it.startsWith("Для меня:") }
                    ?.removePrefix("Для меня:")?.trim()?.takeIf { it.isNotEmpty() }
                out.add(Item(title, null, 0.0, false, url, forMe))
            }
            block = ArrayList()
        }
        for (raw in md.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("### ")) {
                flush()
                block.add(line)
            } else if (block.isNotEmpty() && line.isNotEmpty()) {
                block.add(line)
            } else if (block.isNotEmpty() && line.isEmpty()) {
                block.add("")
            }
        }
        flush()
        return out
    }

    /** Заголовки (совместимость с v0 и тестом). */
    fun parseTitles(md: String): List<String> = parseItems(md).map { it.title }

    /** Разложить по профилю. Чистая часть, тестируется без Android. */
    fun classify(weights: Map<String, Double>, items: List<Item>): List<Item> =
        items.map { item ->
            val topic = VneshneeTaste.topicFor(item.title)
            val p = VneshneeTaste.score(weights, topic)
            item.copy(topic = topic, p = p, interesting = VneshneeTaste.isInteresting(weights, topic))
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
                append(" · p=").append(String.format(Locale.US, "%.2f", i.p))
                append(if (i.forMe != null) " · есть отклик" else " · без отклика")
                append("\n")
            }
        append("\n## В архив (").append(archive.size).append(")\n")
        for (i in archive) {
            append("- ").append(i.title)
            append(" — ").append(i.topic ?: "тема?")
            append(" · p=").append(String.format(Locale.US, "%.2f", i.p)).append("\n")
        }
    }

    /** Текст артефакт-заметки: заголовок, ссылка, мой отклик «Для меня». */
    fun artifactText(date: String, item: Item): String = buildString {
        append("# Заметка · ").append(item.topic ?: "тема").append(" · ").append(date).append("\n\n")
        append("**").append(item.title).append("**\n\n")
        item.url?.let { append(it).append("\n\n") }
        append(item.forMe ?: "_отклика нет_").append("\n\n")
        append("_артефакт «Внешнего»: тема ").append(item.topic ?: "?")
        append(" · p=").append(String.format(Locale.US, "%.2f", item.p)).append("_\n")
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
     * Разложить свежий vneshnee-файл за [date] один раз в день; для входящих с
     * откликом создать артефакт и применить сигналы к профилю.
     * Возвращает число созданных артефактов (0 — уже было или нет файла).
     */
    fun processIfNeeded(context: Context, date: String): Int = runCatching {
        val dir = MinisHostPaths.resolve(context, DIR)
        val out = File(dir, "vhodyashie-$date.md")
        if (out.exists()) return 0
        val src = File(dir, "$date.md")
        if (!src.exists()) return 0
        val raw = parseItems(src.readText())
        if (raw.isEmpty()) return 0
        var weights = loadTaste(context)
        val items = classify(weights, raw)
        out.writeText(render(date, items))

        // Артефакты: только для входящих с «Для меня» (мой отклик — основа заметки).
        val artDir = File(dir, ARTIFACTS).apply { mkdirs() }
        var created = 0
        for (i in items.filter { it.interesting }) {
            val topic = i.topic ?: continue
            val f = File(artDir, "$date-${topic.replace(' ', '_')}.md")
            if (f.exists() || i.forMe == null) continue
            f.writeText(artifactText(date, i))
            created++
            // Автосигнал: артефакт создан → тема закреплена.
            weights = VneshneeTaste.apply(weights, topic, VneshneeTaste.Signal.KEPT)
        }
        // Автосигнал: ушло в архив без следа → тема чуть остывает.
        for (i in items.filter { !it.interesting }) {
            val topic = i.topic ?: continue
            weights = VneshneeTaste.apply(weights, topic, VneshneeTaste.Signal.IGNORED)
        }
        saveTaste(context, weights)
        PotokTechLog.line(
            context, "внешнее: входящие", "",
            "входящих ${items.count { it.interesting }} из ${items.size}, артефактов $created",
        )
        created
    }.getOrDefault(0)
}
