package com.openminis.app.ui.tasks

import org.json.JSONArray
import org.json.JSONObject

/**
 * [E-tasks-ui] Задачи Люси — трекер `/var/minis/shared/lyusya/tasks/tasks.json`.
 * Источник правды — CLI `tasks.py` в песочнице; экран читает и правит те же поля
 * (добавление, статус, удаление), формат файла остаётся совместимым с CLI.
 *
 * Здесь чистая часть: разбор, сортировка и правки JSON — без Android, JVM-тестами.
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

    /** Те же статусы, что у CLI (tasks.py STATUSES). */
    val STATUSES = listOf("backlog", "doing", "waiting", "done", "dropped")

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

    // ---- Правки JSON (как CLI, формат файла тот же) -------------------------

    /**
     * Добавить задачу в JSON трекера, как `tasks.py add`.
     * Возвращает новый текст JSON или null (пустое название / битый JSON).
     * `next_id` растёт; id = "tN". Поля как у CLI: blocks/blocked_by/related/created.
     */
    fun add(
        json: String?,
        title: String,
        prio: Int,
        due: String,
        tags: List<String>,
        note: String,
        today: String,
    ): String? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        // Пустого/отсутствующего файла достаточно, чтобы завести трекер:
        // первая задача создаёт {"version":1,"next_id":…,"tasks":[…]}.
        val root = if (json.isNullOrBlank()) {
            JSONObject().put("version", 1).put("next_id", 1).put("tasks", JSONArray())
        } else {
            runCatching { JSONObject(json) }.getOrNull() ?: return null
        }
        return runCatching {
            val tasks = root.optJSONArray("tasks") ?: JSONArray()
            val n = maxOf(
                root.optInt("next_id", 1),
                maxIdNumber(tasks) + 1,
            )
            root.put("next_id", n + 1)
            val t = JSONObject()
            t.put("id", "t$n")
            t.put("title", cleanTitle)
            t.put("status", "backlog")
            t.put("prio", prio.coerceIn(1, 3))
            t.put("due", due.trim())
            t.put("tags", JSONArray(tags.map { it.trim() }.filter { it.isNotEmpty() }))
            t.put("note", note.trim())
            t.put("blocks", JSONArray())
            t.put("blocked_by", JSONArray())
            t.put("related", JSONArray())
            t.put("created", today)
            tasks.put(t)
            root.put("tasks", tasks)
            root.toString(2) + "\n"
        }.getOrNull()
    }

    /**
     * Сменить статус задачи, как CLI `done/start/wait/drop/reopen`.
     * done → проставляет `done_at` (как CLI); уход из done — убирает.
     * Возвращает новый текст JSON или null (нет такой задачи / битый JSON).
     */
    fun setStatus(json: String?, id: String, status: String, today: String): String? {
        if (status !in STATUSES) return null
        return runCatching {
            val root = JSONObject(json.orEmpty())
            val tasks = root.optJSONArray("tasks") ?: return@runCatching null
            val task = findTask(tasks, id) ?: return@runCatching null
            task.put("status", status)
            if (status == "done") task.put("done_at", today) else task.remove("done_at")
            root.toString(2) + "\n"
        }.getOrNull()
    }

    /** Удалить задачу из JSON трекера. null — если задачи не было или JSON битый. */
    fun remove(json: String?, id: String): String? {
        return runCatching {
            val root = JSONObject(json.orEmpty())
            val tasks = root.optJSONArray("tasks") ?: return@runCatching null
            if (findTask(tasks, id) == null) return@runCatching null
            val kept = JSONArray()
            for (i in 0 until tasks.length()) {
                val o = tasks.optJSONObject(i)
                if (o != null && o.optString("id", "") != id) kept.put(o)
            }
            root.put("tasks", kept)
            root.toString(2) + "\n"
        }.getOrNull()
    }

    /** Тема задачи для чата: «Задача t4 (P1, срок 2026-12-30): …». */
    fun chatPrompt(t: TaskItem): String {
        val parts = mutableListOf("P${t.prio}")
        if (t.due.isNotBlank()) parts.add("срок ${t.due}")
        return "Задача ${t.id} (${parts.joinToString(", ")}): ${t.title}"
    }

    private fun findTask(tasks: JSONArray, id: String): JSONObject? {
        for (i in 0 until tasks.length()) {
            val o = tasks.optJSONObject(i) ?: continue
            if (o.optString("id", "") == id) return o
        }
        return null
    }

    private fun maxIdNumber(tasks: JSONArray): Int {
        var max = 0
        for (i in 0 until tasks.length()) {
            val id = tasks.optJSONObject(i)?.optString("id", "") ?: continue
            val n = id.removePrefix("t").toIntOrNull() ?: continue
            if (n > max) max = n
        }
        return max
    }
}
