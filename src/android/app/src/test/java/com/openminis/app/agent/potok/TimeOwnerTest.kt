package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Этап 2 Потока-демона: что считается пропущенным при догоне. */
class TimeOwnerTest {

    private fun plan(
        nowMinutes: Int = 300,
        dreamTime: Int = 270,
        dreamEnabled: Boolean = true,
        hasDream: Boolean = false,
        initEnabled: Boolean = true,
        lastCheck: Long = 0L,
        interval: Long = 15 * 60_000L,
        now: Long = 300 * 60_000L,
    ) = TimeOwner.missedPlan(
        nowMinutes = nowMinutes,
        dreamTimeMinutes = dreamTime,
        dreamEnabled = dreamEnabled,
        hasDreamToday = hasDream,
        initEnabled = initEnabled,
        initLastCheckMs = lastCheck,
        initIntervalMs = interval,
        nowMs = now,
    )

    @Test
    fun `before the dream time nothing is missed`() {
        // 03:00, сон в 04:30 — ещё не пора
        val out = plan(nowMinutes = 180, dreamTime = 270, initEnabled = false)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `after the dream time without a dream it is missed`() {
        // 05:00, сон в 04:30, сна нет — догоняем
        assertEquals(
            listOf(TimeOwner.Kind.DREAM),
            plan(nowMinutes = 300, dreamTime = 270, initEnabled = false),
        )
    }

    @Test
    fun `an existing dream today is not missed`() {
        assertEquals(
            emptyList<TimeOwner.Kind>(),
            plan(nowMinutes = 300, dreamTime = 270, hasDream = true, initEnabled = false),
        )
    }

    @Test
    fun `initiative is missed when the interval has passed`() {
        val now = 300 * 60_000L
        assertEquals(
            listOf(TimeOwner.Kind.INITIATIVE),
            plan(
                dreamEnabled = false, initEnabled = true,
                lastCheck = now - 16 * 60_000L, interval = 15 * 60_000L, now = now,
            ),
        )
        assertEquals(
            emptyList<TimeOwner.Kind>(),
            plan(
                dreamEnabled = false, initEnabled = true,
                lastCheck = now - 5 * 60_000L, interval = 15 * 60_000L, now = now,
            ),
        )
    }

    @Test
    fun `both built-ins can be missed at once, dream first`() {
        val now = 300 * 60_000L
        assertEquals(
            listOf(TimeOwner.Kind.DREAM, TimeOwner.Kind.INITIATIVE),
            plan(lastCheck = 0L, now = now),
        )
    }

    @Test
    fun `disabled things are never missed`() {
        val out = plan(dreamEnabled = false, initEnabled = false)
        assertTrue(out.isEmpty())
    }

    @Test
    fun `the nearest event wins among rituals and scheduled tasks`() {
        val dream = TimeOwner.Due(TimeOwner.Kind.DREAM, "сон", 10_000L, overdue = false)
        val init = TimeOwner.Due(TimeOwner.Kind.INITIATIVE, "проверка Потока", 5_000L, overdue = false)
        val task = TimeOwner.Due(TimeOwner.Kind.TASK, "дайджест", 3_000L, overdue = false, id = "t1")
        assertEquals(task, TimeOwner.pickNearest(listOf(dream, init, task)))
        assertEquals(init, TimeOwner.pickNearest(listOf(dream, init)))
        assertEquals(null, TimeOwner.pickNearest(emptyList()))
    }

    @Test
    fun `a task due now is marked overdue`() {
        val now = 1_000_000L
        val task = TimeOwner.Due(TimeOwner.Kind.TASK, "задача", now, overdue = true, id = "t2")
        assertEquals(task, TimeOwner.pickNearest(listOf(task)))
    }
}
