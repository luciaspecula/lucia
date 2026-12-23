package com.openminis.app.ui.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [E-tasks-ui] читалка трекера задач: разбор tasks.json и сортировка. */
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
}
