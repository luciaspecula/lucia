package com.openminis.app.agent

import com.openminis.app.data.model.AgentContentPart

/**
 * Тишина как полноценный ответ.
 *
 * Агент, который решил промолчать, не должен оставлять след в чате. Раньше
 * «NO_REPLY» приходилось прятать в отдельный технический чат — иначе он
 * засорял разговор. Это костыль вокруг отсутствующей возможности.
 *
 * Здесь молчание поддержано на уровне ядра: ход считается состоявшимся
 * (инструменты отработали, память обновилась), но сообщения в ленте нет,
 * уведомления нет, непрочитанного нет.
 */
object SilentTurn {

    /** Маркеры молчания. Регистр, markdown и пунктуация не важны. */
    private val MARKERS = setOf("no_reply", "noreply", "silence", "тишина")

    /**
     * Приводит текст к «голому» виду: без markdown-обвязки, кавычек, ведущих
     * точек и хвостовой пунктуации.
     *
     * [T-no-reply-hardening] Причина: модель писала `NO_REPLY.`, `**NO_REPLY**`,
     * `"NO_REPLY"`, `> NO_REPLY` — ни один вариант не совпадал с точным
     * «no_reply», и маркер попадал в ленту как сообщение.
     */
    private fun bare(text: String): String = text.trim()
        .trim('`', '*', '_', '~', '"', '\'', '«', '»', '“', '”', '‘', '’', '>', ' ')
        .trimEnd('.', '!', '?', '…', ',', ';', ':')
        .trim()
        .lowercase()

    fun isMarker(text: String): Boolean {
        val t = bare(text)
        if (t.isEmpty()) return false
        if (t in MARKERS) return true
        // Несколько маркеров подряд («NO_REPLY. NO_REPLY») — тоже тишина.
        // Токены режем по любому небуквенному разделителю, сохраняя «_».
        val tokens = t.split(Regex("[^\\p{L}\\p{N}_]+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return false
        return tokens.all { tok -> MARKERS.any { it == tok || it.replace("_", "") == tok.replace("_", "") } }
    }

    /**
     * [T-no-reply-stream] Текст ещё «в пути»: модель уже начала печатать
     * маркер, но ход не закончился. Прятать нужно сразу, иначе NO_REPLY
     * мелькает в живом баббле всё время, пока идёт ответ.
     *
     * Осторожно: короткое «n» — тоже префикс «no_reply», поэтому прячем только
     * когда текст явно похож на маркер (регулярка), а не по любому совпадению.
     */
    private val PREFIX_RE = Regex(
        """^(?:[.`*_>"«\s]*)(?:no_?repl|norepl|silence|тишин|no_r|no_)""",
        RegexOption.IGNORE_CASE,
    )

    fun isMarkerPrefix(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (isMarker(t)) return true
        if (t.length > 24) return false
        return PREFIX_RE.containsMatchIn(t)
    }


    /**
     * [T-no-reply-line] «Готово.\n\nNO_REPLY»: маркер отдельной строкой в конце
     * обычного ответа. Целиком это не маркер, поэтому раньше проходил. Убираем
     * строки, которые сами по себе — маркер или его префикс; если остальная
     * часть пустая — вернём пустую строку.
     */
    fun stripMarkerLines(text: String): String {
        if (text.isEmpty()) return text
        val lines = text.split("\n")
        val kept = lines.filter { line ->
            val l = line.trim()
            if (l.isEmpty()) return@filter true
            !(isMarker(l) || isMarkerPrefix(l))
        }
        return kept.joinToString("\n").trimEnd()
    }
    /**
     * Тот же набор частей, но без текстовых частей, которые целиком являются
     * маркером молчания.
     *
     * [T-no-reply-with-tools] Раньше маркер вычищался только когда ход ЦЕЛИКОМ
     * тихий (без инструментов). Если агент сначала вызывал инструменты, а
     * потом писал `NO_REPLY`, текст попадал в базу и был виден после перезахода
     * в чат — в живом баббле его гасил отдельный фильтр, а в БД — никто.
     */
    fun withoutMarkers(parts: List<AgentContentPart>): List<AgentContentPart> {
        val out = ArrayList<AgentContentPart>(parts.size)
        for (p in parts) {
            if (p is AgentContentPart.Text) {
                // [T-no-reply-line] Сначала строки-маркеры внутри текста, потом
                // целиком маркерные части.
                val s = stripMarkerLines(p.text)
                if (s.isNotBlank()) out.add(AgentContentPart.Text(s))
            } else {
                out.add(p)
            }
        }
        return out
    }

    /**
     * Ход тихий, если в нём нет работы (инструментов, картинок) и весь текст —
     * маркер молчания или пустота. Ход с инструментами тихим не считаем:
     * агент что-то сделал, даже если решил не говорить.
     */
    fun isSilent(parts: List<AgentContentPart>): Boolean {
        if (parts.isEmpty()) return true
        if (parts.any { it !is AgentContentPart.Text }) return false
        val text = parts.filterIsInstance<AgentContentPart.Text>().joinToString("") { it.text }.trim()
        return text.isEmpty() || isMarker(text)
    }
}
