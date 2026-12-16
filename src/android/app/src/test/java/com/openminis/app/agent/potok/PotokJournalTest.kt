package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Этап 1 Потока-демона: строка журнала решений. */
class PotokJournalTest {

    @Test
    fun `a decision serialises to one JSON line`() {
        val line = PotokJournal.jsonLine(
            PotokJournal.Entry(
                ts = 1_765_800_000_000L,
                question = "есть ли о чём сказать",
                p = 0.31415,
                source = "rules",
                limiter = "none",
                action = "nothing",
                outcome = "-",
            ),
        )
        assertEquals(
            """{"ts":1765800000,"q":"есть ли о чём сказать","p":0.314,"src":"rules","limit":"none","action":"nothing","out":"-"}""",
            line,
        )
        assertFalse("one line, no newline inside", line.contains('\n'))
    }

    @Test
    fun `quotes, backslashes and newlines are escaped`() {
        val line = PotokJournal.jsonLine(
            PotokJournal.Entry(
                ts = 0,
                question = "он сказал \"да\"\nи\\так",
                action = "message",
                outcome = "соц",
            ),
        )
        assertTrue(line.contains("он сказал \\\"да\\\"\\nи\\\\так"))
        assertEquals("one physical line", 0, line.count { it == '\n' })
    }

    @Test
    fun `missing probability is null, not zero`() {
        val line = PotokJournal.jsonLine(PotokJournal.Entry(ts = 0, question = "q", p = null))
        assertTrue(line.contains("\"p\":null"))
    }

    @Test
    fun `journal file name is per day`() {
        assertEquals("journal-2026-12-16.jsonl", PotokJournal.fileName("2026-12-16"))
    }
}
