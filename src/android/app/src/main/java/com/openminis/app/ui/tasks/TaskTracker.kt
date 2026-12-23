package com.openminis.app.ui.tasks

import org.json.JSONObject

/**
 * [E-tasks-ui] Задачи Люси — читалка трекера `/var/minis/shared/lyusya/tasks/tasks.json`
 * (источник правды — CLI `tasks.py` в песочнице; экран только показывает).
 *
 * Здесь чистая часть: разбор JSON и сортировка — без Android, JVM-тестами.
 */
data class TaskItem(
    val id: String,
    val title: String,
    val status: String,
    val prio: Int,
    val due: String,
    val tags: List<String>,
    val note: String,
)

object TaskTracker {

    const val FILE = "/var/minis/shared/lyusya/tasks/tasks.json"

    private val ACTIVE = setOf("backlog", "doing", "waiting")

    /** JSON трекера → задачи; мусор/пустое → пусто. Никогда не бросает. */
    fun parse(json: String?): List<TaskItem> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONObject(json).optJSONArray("tasks") ?: return@runCatching emptyList()
            val out = mutableListOf<TaskItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "")
                val title = o.optString("title", "")
                if (id.isEmpty() || title.isEmpty()) continue
                val tags = mutableListOf<String>()
                o.optJSONArray("tags")?.let { a ->
                    for (j in 0 until a.length()) {
                        val s = a.optString(j, "")
                        if (s.isNotEmpty()) tags.add(s)
                    }
                }
                out.add(
                    TaskItem(
                        id = id,
                        title = title,
                        status = o.optString("status", "backlog"),
                        prio = o.optInt("prio", 3).coerceIn(1, 3),
                        due = o.optString("due", ""),
                        tags = tags,
                        note = o.optString("note", ""),
                    ),
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    fun isActive(t: TaskItem): Boolean = t.status in ACTIVE

    /** Активные — по приоритету, потом по сроку, потом по id. */
    fun sorted(items: List<TaskItem>): List<TaskItem> =
        items.filter { isActive(it) }.sortedWith(
            compareBy({ it.prio }, { it.due.ifBlank { "9999-99-99" } }, { it.id }),
        )

    /** Строка статуса для значка: ▶ / ⏳ / · (как в CLI). */
    fun statusMark(status: String): String = when (status) {
        "doing" -> "▶"
        "waiting" -> "⏳"
        "done" -> "✓"
        "dropped" -> "✗"
        else -> "·"
    }

    fun isOverdue(t: TaskItem, today: String): Boolean =
        isActive(t) && t.due.isNotBlank() && t.due < today
}
