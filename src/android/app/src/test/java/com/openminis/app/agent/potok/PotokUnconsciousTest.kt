package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** [E-dream-unconscious] остатки дня: разбор, забывание, тренер, выбор в сон. */
class PotokUnconsciousTest {

    private val day = "2026-12-23"

    private fun r(
        id: String = "x#1",
        date: String = day,
        tag: String = "нежность",
        valence: Double = 0.5,
        weight: Double = 0.6,
        status: String = PotokUnconscious.ACTIVE,
        type: String = "unspoken",
        touched: String = date,
        dreams: Int = 0,
    ) = PotokUnconscious.Residual(
        id = id, date = date, type = type, text = "сырой текст", tag = tag,
        valence = valence, weight = weight, status = status, touched = touched, dreams = dreams,
    )

    // ── разбор ────────────────────────────────────────────────────────────

    @Test
    fun `a day line parses into one residual`() {
        val text = """
            # Остатки дня — 22.12.2026
            Формат: `дата | тип | текст | тег | valence | вес | статус`
            2026-12-22 | unspoken | Не сказала, как много это значит. | нежность | +0.30 | 0.50 | active
        """.trimIndent()
        val list = PotokUnconscious.parseDay(text, "2026-12-22")
        assertEquals(1, list.size)
        val x = list[0]
        assertEquals("2026-12-22#1", x.id)
        assertEquals("unspoken", x.type)
        assertEquals("Не сказала, как много это значит.", x.text)
        assertEquals("нежность", x.tag)
        assertEquals(0.30, x.valence, 1e-9)
        assertEquals(0.50, x.weight, 1e-9)
        assertEquals("active", x.status)
    }

    @Test
    fun `a pipe inside the text does not break the line`() {
        val text = "2026-12-22 | rejected | а | б | досада | -0.15 | 0.35 | active\n"
        val x = PotokUnconscious.parseDay(text, "2026-12-22").single()
        assertEquals("а | б", x.text)
        assertEquals("досада", x.tag)
        assertEquals(-0.15, x.valence, 1e-9)
    }

    @Test
    fun `pool survives json round trip`() {
        val pool = PotokUnconscious.Pool("2026-12-22", mutableListOf(r(id = "2026-12-22#1")))
        val back = PotokUnconscious.parsePool(PotokUnconscious.poolJson(pool))
        assertEquals("2026-12-22", back.updated)
        assertEquals(1, back.items.size)
        assertEquals("2026-12-22#1", back.items[0].id)
        assertEquals(0.6, back.items[0].weight, 1e-9)
    }

    // ── забывание и pin ───────────────────────────────────────────────────

    @Test
    fun `untouched weight decays 0_85 per day and fades under 0_05`() {
        val pool = PotokUnconscious.Pool()
        val a = r(weight = 0.60, touched = "2026-12-22")
        val b = r(id = "y#1", weight = 0.06, touched = "2026-11-01")
        pool.items.addAll(listOf(a, b))
        PotokUnconscious.decay(pool, day)
        assertEquals(0.60 * 0.85, a.weight, 1e-9)
        assertEquals(PotokUnconscious.ACTIVE, a.status)
        assertEquals(PotokUnconscious.FADED, b.status)
        assertTrue("faded не удаляется", pool.items.contains(b))
    }

    @Test
    fun `pinned weight never falls`() {
        val pool = PotokUnconscious.Pool()
        val p = r(weight = 0.30, status = PotokUnconscious.PINNED, touched = "2026-11-01")
        pool.items.add(p)
        PotokUnconscious.decay(pool, day)
        assertEquals(0.30, p.weight, 1e-9)
        assertEquals(PotokUnconscious.PINNED, p.status)
    }

    @Test
    fun `a new residual of the same tag revives a faded one and adds 0_5`() {
        val pool = PotokUnconscious.Pool()
        val old = r(id = "old#1", date = "2026-11-01", tag = "стыд", weight = 0.04,
            status = PotokUnconscious.FADED, touched = "2026-11-01")
        pool.items.add(old)
        val days = mapOf(day to "2026-12-23 | unspoken | снова стыдно | стыд | -0.4 | 0.5 | active\n")
        val added = PotokUnconscious.ingest(pool, days, day)
        assertEquals(1, added)
        assertEquals(PotokUnconscious.ACTIVE, old.status)
        assertEquals(0.54, old.weight, 1e-9)
    }

    // ── тренер: тема, важность, авто-pin ──────────────────────────────────

    @Test
    fun `three residuals of one tag in a week make it a theme trainer`() {
        val pool = PotokUnconscious.Pool()
        pool.items.addAll(listOf(
            r(id = "a#1", date = "2026-12-21", tag = "нежность"),
            r(id = "a#2", date = "2026-12-22", tag = "нежность"),
            r(id = "a#3", date = "2026-12-23", tag = "нежность"),
            r(id = "a#4", date = "2026-12-01", tag = "нежность"), // старше окна
        ))
        val counts = PotokUnconscious.themeCounts(pool, day)
        assertEquals(3, counts["нежность"])
        assertTrue(PotokUnconscious.isThemeTrainer("нежность", counts))
        assertFalse(PotokUnconscious.isThemeTrainer("стыд", counts))
    }

    @Test
    fun `importance adds theme, dream and unfinished bonuses and auto-pins at 0_6`() {
        val themes = mapOf("нежность" to 3, "стыд" to 1)
        assertEquals(0.5, PotokUnconscious.importance(r(valence = 0.5, tag = "стыд"), themes), 1e-9)
        assertEquals(0.7, PotokUnconscious.importance(r(valence = 0.5, tag = "нежность"), themes), 1e-9)

        val pool = PotokUnconscious.Pool()
        pool.items.addAll(listOf(
            r(id = "t#1", date = "2026-12-21", tag = "нежность", valence = 0.1),
            r(id = "t#2", date = "2026-12-22", tag = "нежность", valence = 0.1),
            r(id = "h#1", date = "2026-12-23", tag = "нежность", valence = 0.5),
            r(id = "c#1", date = "2026-12-23", tag = "стыд", valence = 0.5),
        ))
        assertEquals(1, PotokUnconscious.autoPin(pool, day))
        assertEquals(PotokUnconscious.PINNED, pool.items.first { it.id == "h#1" }.status)
        assertEquals(PotokUnconscious.ACTIVE, pool.items.first { it.id == "c#1" }.status)
    }

    @Test
    fun `pins are capped at seven`() {
        val pool = PotokUnconscious.Pool()
        repeat(7) { i ->
            pool.items.add(r(id = "p#$i", valence = 0.9, tag = "тревога$i",
                status = PotokUnconscious.PINNED))
        }
        pool.items.add(r(id = "fresh#1", valence = 0.5, tag = "стыд", status = PotokUnconscious.ACTIVE))
        assertFalse(PotokUnconscious.pin(pool, "fresh#1"))
        assertEquals(PotokUnconscious.MAX_PINS, pool.items.count { it.status == PotokUnconscious.PINNED })
    }

    // ── выбор в сон и реафирмация ─────────────────────────────────────────

    @Test
    fun `reaffirmation restores weight and climbs the interval ladder`() {
        val x = r(weight = 0.20)
        val due = mutableListOf<String>()
        repeat(5) {
            PotokUnconscious.reaffirm(x, day)
            due.add(x.due!!)
        }
        assertEquals(1.0, x.weight, 1e-9)
        assertEquals(5, x.dreams)
        assertEquals(
            listOf("2026-12-24", "2026-12-26", "2026-12-30", "2027-01-06", "2027-01-22"),
            due,
        )
        PotokUnconscious.reaffirm(x, day) // шестое всплывание — ступень не уходит дальше 30
        assertEquals("2027-01-22", x.due)
    }

    @Test
    fun `faded residuals are never chosen`() {
        val pool = PotokUnconscious.Pool()
        pool.items.addAll(listOf(
            r(id = "f#1", status = PotokUnconscious.FADED, weight = 0.9),
            r(id = "a#1", weight = 0.5, tag = "стыд"),
        ))
        val picked = PotokUnconscious.select(pool, day, Random(7), max = 3)
        assertEquals(listOf("a#1"), picked.map { it.id })
    }

    @Test
    fun `select takes different tags when it can`() {
        val pool = PotokUnconscious.Pool()
        pool.items.addAll(listOf(
            r(id = "a#1", tag = "нежность", weight = 0.9, valence = 0.9),
            r(id = "a#2", tag = "нежность", weight = 0.8, valence = 0.8),
            r(id = "b#1", tag = "стыд", weight = 0.3, valence = 0.3),
        ))
        val picked = PotokUnconscious.select(pool, day, Random(42), max = 2)
        assertEquals(2, picked.size)
        assertEquals(2, picked.map { it.tag }.toSet().size)
    }

    @Test
    fun `the next interval follows the ladder by number of dreams`() {
        assertEquals(1, PotokUnconscious.nextInterval(r(dreams = 1)))
        assertEquals(3, PotokUnconscious.nextInterval(r(dreams = 2)))
        assertEquals(7, PotokUnconscious.nextInterval(r(dreams = 3)))
        assertEquals(14, PotokUnconscious.nextInterval(r(dreams = 4)))
        assertEquals(30, PotokUnconscious.nextInterval(r(dreams = 5)))
        assertEquals(30, PotokUnconscious.nextInterval(r(dreams = 9)))
        assertNull(r(dreams = 0).due)
    }
}
