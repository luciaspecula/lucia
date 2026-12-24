package com.openminis.app.ui.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [E-tasks-ui] трекер задач: разбор tasks.json, сортировка и правки как CLI. */
class TaskTrackerTest {

    private val json = """
        {"version":1,"next_id":5,"tasks":[
          {"id":"t1","title":"Диплом: письмо куратору","status":"backlog","prio":1,
           "due":"2026-12-24","tags":["диплом"],"note":"написать"},
          {"id":"t2","title":"КНОТЛАНГ","status":"backlog","prio":2,"due":"","tags":[]},
          {"id":"t3","title":"Поток: калибровка","status":"waiting","prio":2,"due":"2026-12-30",
           "tags":["поток"]},
          {"id":"t4","title":"Старое","status":"done","prio":3,"due":"","tags":[]}
        ]}
    """.trimIndent()

    @Test
    fun `tasks parse from the tracker json`() {
        val list = TaskTracker.parse(json)
        assertEquals(4, list.size)
        val t1 = list.first { it.id == "t1" }
        assertEquals("Диплом: письмо куратору", t1.title)
        assertEquals("backlog", t1.status)
        assertEquals(1, t1.prio)
        assertEquals("2026-12-24", t1.due)
        assertEquals(listOf("диплом"), t1.tags)
        assertEquals("написать", t1.note)
    }

    @Test
    fun `empty or broken json gives no tasks`() {
        assertTrue(TaskTracker.parse(null).isEmpty())
        assertTrue(TaskTracker.parse("").isEmpty())
        assertTrue(TaskTracker.parse("не json").isEmpty())
        assertTrue(TaskTracker.parse("""{"tasks":[]}""").isEmpty())
    }

    @Test
    fun `sorted keeps only active tasks by prio then due`() {
        val sorted = TaskTracker.sorted(TaskTracker.parse(json))
        assertEquals(listOf("t1", "t3", "t2"), sorted.map { it.id })
        assertFalse(sorted.any { it.status == "done" })
    }

    @Test
    fun `overdue is an active task with a past due date`() {
        val list = TaskTracker.parse(json)
        val t1 = list.first { it.id == "t1" }
        assertTrue(TaskTracker.isOverdue(t1, "2026-12-25"))
        assertFalse(TaskTracker.isOverdue(t1, "2026-12-24"))
        val done = list.first { it.id == "t4" }
        assertFalse("done never overdue", TaskTracker.isOverdue(done, "2099-01-01"))
    }

    @Test
    fun `status marks match the cli`() {
        assertEquals("▶", TaskTracker.statusMark("doing"))
        assertEquals("⏳", TaskTracker.statusMark("waiting"))
        assertEquals("·", TaskTracker.statusMark("backlog"))
        assertEquals("✓", TaskTracker.statusMark("done"))
        assertEquals("✗", TaskTracker.statusMark("dropped"))
    }

    // ---- правки JSON ---------------------------------------------------------

    @Test
    fun `add appends a task with the next id and bumps next_id`() {
        val out = TaskTracker.add(json, "Изолированные чаты", 2, "2026-12-31", listOf("ui", "идея"), "подумать", "2026-12-24")
        assertNotNull(out)
        val list = TaskTracker.parse(out)
        assertEquals(5, list.size)
        val t5 = list.first { it.id == "t5" }
        assertEquals("Изолированные чаты", t5.title)
        assertEquals("backlog", t5.status)
        assertEquals(2, t5.prio)
        assertEquals("2026-12-31", t5.due)
        assertEquals(listOf("ui", "идея"), t5.tags)
        assertEquals("подумать", t5.note)
        assertEquals(6, org.json.JSONObject(out!!).getInt("next_id"))
    }

    @Test
    fun `add rejects an empty title and broken json`() {
        assertNull(TaskTracker.add(json, "   ", 1, "", emptyList(), "", "2026-12-24"))
        assertNull(TaskTracker.add("не json", "x", 1, "", emptyList(), "", "2026-12-24"))
    }

    @Test
    fun `add starts a fresh tracker when the file is empty or missing`() {
        for (empty in listOf(null, "")) {
            val out = TaskTracker.add(empty, "Первая", 1, "", emptyList(), "", "2026-12-24")
            assertNotNull(out)
            val list = TaskTracker.parse(out)
            assertEquals(1, list.size)
            assertEquals("t1", list[0].id)
            assertEquals(1, org.json.JSONObject(out!!).getInt("version"))
            assertEquals(2, org.json.JSONObject(out).getInt("next_id"))
        }
    }

    @Test
    fun `setStatus marks done and clears done_at when leaving done`() {
        val done = TaskTracker.setStatus(json, "t2", "done", "2026-12-24")
        assertNotNull(done)
        val t2 = TaskTracker.parse(done).first { it.id == "t2" }
        assertEquals("done", t2.status)
        assertEquals("2026-12-24", org.json.JSONObject(done!!).getJSONArray("tasks").getJSONObject(1).getString("done_at"))

        val reopened = TaskTracker.setStatus(done, "t2", "backlog", "2026-12-25")
        val t2again = org.json.JSONObject(reopened!!).getJSONArray("tasks").getJSONObject(1)
        assertEquals("backlog", t2again.getString("status"))
        assertFalse("done_at уходит при reopen", t2again.has("done_at"))
    }

    @Test
    fun `setStatus rejects unknown id, unknown status and broken json`() {
        assertNull(TaskTracker.setStatus(json, "t99", "done", "2026-12-24"))
        assertNull(TaskTracker.setStatus(json, "t1", "maybe", "2026-12-24"))
        assertNull(TaskTracker.setStatus("не json", "t1", "done", "2026-12-24"))
    }

    @Test
    fun `remove drops only the given task`() {
        val out = TaskTracker.remove(json, "t2")
        assertNotNull(out)
        val ids = TaskTracker.parse(out).map { it.id }
        assertEquals(listOf("t1", "t3", "t4"), ids)
        assertNull(TaskTracker.remove(json, "t99"))
    }

    @Test
    fun `chat prompt carries id, prio, due and title`() {
        val t = TaskTracker.parse(json).first { it.id == "t1" }
        assertEquals("Задача t1 (P1, срок 2026-12-24): Диплом: письмо куратору", TaskTracker.chatPrompt(t))
    }
}
