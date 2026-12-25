package com.openminis.app.provider

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage

/**
 * [T-image-stubs] Денис 18.12: старые картинки не должны ехать в каждый запрос
 * пикселями. Каждая картинка уже лежит файлом (uploads/ или media/), а в
 * истории на каждый следующий ход она превращалась в base64 в теле запроса —
 * этот чат набрал 4.5 млн символов, из которых ~1.8 млн — картинки.
 *
 * Правило: пиксели видит только текущий ход (последнее сообщение пользователя
 * и всё, что после него до конца хода). Всё, что старше, — текстовая ссылка на
 * файл + краткое описание (если известно). Захочу пересмотреть — read_image по
 * пути вернёт байты (файл на диске).
 *
 * [T-image-stubs-once] Денис 25.12: и внутри текущего хода пиксели нужны
 * только один раз — первый запрос хода. Как только в истории после картинки
 * появился ответ модели (assistant), следующий запрос несёт уже заглушку с
 * описанием, а не base64 (в ходу с инструментами LLM-вызовов бывает десятки,
 * и картинка ехала в каждом).
 *
 * Чистая логика без ввода-вывода: описание приходит через [describe], хранилище
 * и сеть — снаружи (ImageDescriptions / ChatViewModel).
 */
object ImageStubs {

    /** Текст вместо картинки. Путь и описание — что известно, остальное опускаем. */
    fun placeholder(linuxPath: String?, description: String?): String {
        val path = linuxPath?.trim()?.takeIf { it.isNotEmpty() }
        val desc = description?.trim()?.takeIf { it.isNotEmpty() }
        val head = when {
            path != null && desc != null -> "[image: $path — $desc]"
            path != null -> "[image: $path]"
            desc != null -> "[image — $desc]"
            else -> "[image]"
        }
        return if (path != null) {
            "$head (pixels were not re-sent; use read_image $path to view again)"
        } else head
    }

    /** Начало хода пользователя: его сообщение, без tool-результатов и служебных заметок. */
    fun isUserTurnStart(m: LLMMessage): Boolean {
        if (m.role != LLMMessage.Role.USER) return false
        if (m.contentParts.any { it is AgentContentPart.ToolResult }) return false
        val text = m.content.ifBlank {
            m.contentParts.filterIsInstance<AgentContentPart.Text>().joinToString("\n") { it.text }
        }.trim()
        if (text.isNotEmpty()) {
            if (text.startsWith("<system-reminder>") || text.startsWith("<agent_callback")) return false
            return true
        }
        // Сообщение без текста, но с картинкой — тоже ход пользователя.
        return m.contentParts.any { it is AgentContentPart.ImageData } || m.imageParts.isNotEmpty()
    }

    /** Индекс последнего хода пользователя; -1 — такого нет. */
    fun lastUserTurnIndex(messages: List<LLMMessage>): Int {
        for (i in messages.indices.reversed()) {
            if (isUserTurnStart(messages[i])) return i
        }
        return -1
    }

    private fun hasImages(m: LLMMessage): Boolean =
        m.imageParts.isNotEmpty() || m.contentParts.any {
            it is AgentContentPart.ImageData ||
                (it is AgentContentPart.ToolResult && it.imageData != null)
        }

    /**
     * Заменяет картинки на текстовые заглушки: старше последнего хода
     * пользователя — всегда, а внутри текущего хода — как только после
     * картинки в истории появился assistant-ответ (модель её уже видела).
     * Возвращает исходный список, если менять нечего.
     */
    fun apply(
        messages: List<LLMMessage>,
        describe: (String?) -> String? = { null },
    ): List<LLMMessage> {
        val from = lastUserTurnIndex(messages)
        if (from < 0) return messages
        var changed = false
        val out = messages.toMutableList()
        // [T-image-stubs-once] Идём с конца: как только встретили assistant-ответ,
        // всё, что левее него (в текущем ходу), модель уже видела — пиксели
        // заменяем. Первый запрос хода assistant ещё не имеет, поэтому картинка
        // уходит пикселями ровно один раз.
        var assistantAfter = false
        for (i in messages.lastIndex downTo 0) {
            val m = out[i]
            if ((i < from || assistantAfter) && hasImages(m)) {
                val stubbed = stubImages(m, describe)
                if (stubbed !== m) {
                    out[i] = stubbed
                    changed = true
                }
            }
            if (m.role == LLMMessage.Role.ASSISTANT) assistantAfter = true
        }
        return if (changed) out else messages
    }

    /** Картинки одного сообщения → текстовые заглушки; без картинок возвращает [m] как есть. */
    private fun stubImages(m: LLMMessage, describe: (String?) -> String?): LLMMessage {
        val newParts = ArrayList<AgentContentPart>(m.contentParts.size + 1)
        var stubbedInContent = false
        for (p in m.contentParts) {
            when (p) {
                is AgentContentPart.ImageData -> {
                    newParts.add(AgentContentPart.Text(placeholder(p.linuxPath, describe(p.linuxPath))))
                    stubbedInContent = true
                }
                is AgentContentPart.ToolResult -> {
                    val img = p.imageData
                    if (img != null) {
                        val stub = placeholder(p.imageLinuxPath, describe(p.imageLinuxPath))
                        val content = if (p.content.isEmpty()) stub else p.content + "\n" + stub
                        newParts.add(p.copy(content = content, imageData = null, imageMimeType = null))
                        stubbedInContent = true
                    } else {
                        newParts.add(p)
                    }
                }
                else -> newParts.add(p)
            }
        }
        // Картинки, лежавшие только в imageParts (без ImageData в contentParts).
        if (m.imageParts.isNotEmpty() && !stubbedInContent) {
            val first = m.imageParts.first()
            newParts.add(AgentContentPart.Text(placeholder(first.linuxPath, describe(first.linuxPath))))
        }
        return m.copy(contentParts = newParts, imageParts = emptyList())
    }
}
