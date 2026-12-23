package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [E-potok-events] событийный вход Потока: разбор inbox и таблица эффектов. */
class PotokEventsTest {

    @Test
    fun `an event line parses into kind, detail and ts`() {
        val e = PotokEvents.parseLine("""{"kind":"build_failed","detail":"preflight FAIL: тесты","ts":1766000000}""")!!
        assertEquals("build_failed", e.kind)
        assertEquals("preflight FAIL: тесты", e.detail)
        assertEquals(1766000000L, e.ts)
    }

    @Test
    fun `junk and lines without kind are skipped`() {
        assertNull(PotokEvents.parseLine(""))
        assertNull(PotokEvents.parseLine("# комментарий"))
        assertNull(PotokEvents.parseLine("не json"))
        assertNull(PotokEvents.parseLine("""{"detail":"без вида"}"""))
    }

    @Test
    fun `the inbox text yields only valid events`() {
        val text = """
            {"kind":"deadline","detail":"диплом куратору"}
            not json
            {"kind":"MAIL","detail":"письмо"}
            {"detail":"без вида"}
        """.trimIndent()
        val list = PotokEvents.parse(text)
        assertEquals(listOf("deadline", "mail"), list.map { it.kind })
    }

    @Test
    fun `build_failed pushes anxiety and unfinished`() {
        val e = PotokEvents.Event("build_failed", "preflight FAIL")
        val eff = PotokEvents.effectsOf(e)
        assertEquals(2, eff.size)
        assertEquals(PotokHeart.Channel.ANXIETY, eff[0].channel)
        assertEquals(0.20, eff[0].delta, 1e-9)
        assertEquals(PotokHeart.Channel.UNFINISHED, eff[1].channel)
        assertEquals(0.10, eff[1].delta, 1e-9)
    }

    @Test
    fun `an unknown kind changes nothing`() {
        assertTrue(PotokEvents.effectsOf(PotokEvents.Event("что-то_новое")).isEmpty())
        assertEquals(0.0, PotokEvents.totalPush(PotokEvents.Event("unknown")), 1e-9)
    }

    @Test
    fun `an event pushes at most 0_30 per channel`() {
        for (kind in PotokEvents.known()) {
            for (eff in PotokEvents.effectsOf(PotokEvents.Event(kind))) {
                assertTrue("${eff.channel} ${eff.delta}", kotlin.math.abs(eff.delta) <= PotokEvents.MAX_EVENT_DELTA + 1e-9)
            }
        }
    }

    @Test
    fun `an event only nudges the drives - the arbitrage still decides`() {
        // event-эффекты малы: сами по себе событие не означает «сказать»
        val eff = PotokEvents.effectsOf(PotokEvents.Event("mail"))
        assertEquals(listOf(PotokHeart.Channel.CURIOSITY), eff.map { it.channel })
        assertEquals(0.12, eff[0].delta, 1e-9)
    }

    @Test
    fun `tech line carries kind and detail`() {
        assertEquals(
            "событие deadline — диплом куратору",
            PotokEvents.techLine(PotokEvents.Event("deadline", "диплом куратору")),
        )
        assertEquals("событие sensor", PotokEvents.techLine(PotokEvents.Event("sensor")))
    }
}
