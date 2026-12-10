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

    /** Маркеры молчания. Регистр и обрамляющие пробелы не важны. */
    private val MARKERS = setOf("no_reply", "noreply", "silence", "тишина")

    fun isMarker(text: String): Boolean {
        // [A2-no-reply] Служебная точка-префикс (".NO_REPLY") — тот же маркер:
        // фоновые ходы иногда пишут его с ведущей точкой, и он проскальзывал
        // в ленту как видимый текст. Снимаем её, как и backtick-обрамление.
        val t = text.trim().lowercase().removeSurrounding("`").trim()
            .removePrefix(".").trim()
        return t in MARKERS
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
