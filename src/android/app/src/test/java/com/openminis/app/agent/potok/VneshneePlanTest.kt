package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

/** Behaviour of the «форточка» plan: how many signals to read and on which topics. */
class VneshneePlanTest {

    private val topics = listOf("ИИ и агенты", "наука")

    @Test
    fun `items follow ceil of curiosity times limit`() {
        val limit = 10
        for (c in listOf(0.1, 0.25, 0.5, 0.77, 1.0)) {
            val expected = minOf(limit, maxOf(1, ceil(c * limit).toInt()))
            assertEquals("curiosity=$c", expected, VneshneePlan.plan(limit, topics, c).itemsToRead)
        }
        assertEquals(4, VneshneePlan.plan(10, topics, 0.31).itemsToRead)
        assertEquals(1, VneshneePlan.plan(4, topics, 0.2).itemsToRead) // ceil(0.8) = 1
    }

    @Test
    fun `zero curiosity still reads one signal`() {
        assertEquals(1, VneshneePlan.plan(5, topics, 0.0).itemsToRead)
        assertEquals(1, VneshneePlan.plan(5, topics, -0.5).itemsToRead)
        assertEquals(1, VneshneePlan.plan(5, topics, Double.NaN).itemsToRead)
    }

    @Test
    fun `items never exceed the limit and full curiosity reads the whole limit`() {
        assertEquals(5, VneshneePlan.plan(5, topics, 1.0).itemsToRead)
        assertEquals(5, VneshneePlan.plan(5, topics, 3.0).itemsToRead)
        assertEquals(1, VneshneePlan.plan(1, topics, 1.0).itemsToRead)
    }

    @Test
    fun `limit is clamped to 1 to 20`() {
        assertEquals(1, VneshneePlan.plan(0, topics, 1.0).itemsToRead)
        assertEquals(1, VneshneePlan.plan(-7, topics, 1.0).itemsToRead)
        assertEquals(VneshneePlan.MAX_LIMIT, VneshneePlan.plan(1000, topics, 1.0).itemsToRead)
        assertEquals(10, VneshneePlan.plan(1000, topics, 0.5).itemsToRead)
    }

    @Test
    fun `topics are trimmed and blanks dropped`() {
        assertEquals(listOf("ИИ", "мир"), VneshneePlan.normalizeTopics(listOf("  ИИ ", "", "мир", "   ", "\t")))
    }

    @Test
    fun `duplicate topics are removed ignoring case and order is kept`() {
        assertEquals(
            listOf("Наука", "ИИ"),
            VneshneePlan.normalizeTopics(listOf("Наука", "наука", "НАУКА", "ИИ", "ии")),
        )
        // The first spelling wins after trim ("market"), dedupe is case-insensitive.
        assertEquals(
            listOf("market"),
            VneshneePlan.normalizeTopics(listOf(" market ", "MARKET")),
        )
    }

    @Test
    fun `an empty list falls back to the default topics`() {
        assertEquals(VneshneePlan.DEFAULT_TOPICS, VneshneePlan.normalizeTopics(emptyList()))
        assertEquals(VneshneePlan.DEFAULT_TOPICS, VneshneePlan.normalizeTopics(listOf("", " ")))
        assertEquals(VneshneePlan.DEFAULT_TOPICS, VneshneePlan.plan(5, emptyList(), 0.5).topics)
    }

    @Test
    fun `topic list is capped at MAX_TOPICS`() {
        val many = (1 until 100).map { "тема-$it" }
        val out = VneshneePlan.normalizeTopics(many)
        assertEquals(VneshneePlan.MAX_TOPICS, out.size)
        assertEquals("тема-1", out.first())
        assertEquals("тема-${VneshneePlan.MAX_TOPICS}", out.last())
    }

    @Test
    fun `plan returns normalized topics`() {
        val r = VneshneePlan.plan(5, listOf(" наука ", "наука"), 0.5)
        assertEquals(listOf("наука"), r.topics)
        assertEquals(3, r.itemsToRead)
    }

    // ── ritualPrompt ──────────────────────────────────────────────────────

    @Test
    fun `default ritual prompt carries the number and the topics`() {
        val p = VneshneePlan.ritualPrompt(3, listOf("наука", "мир"))
        assertEquals(VneshneePlan.DEFAULT_PROMPT_TEMPLATE, "Прочти {n} сигналов по темам: {topics}.")
        assertEquals("Прочти 3 сигналов по темам: наука, мир.", p)
        assertTrue(p.contains("3"))
        assertTrue(p.contains("наука"))
        assertTrue(p.contains("мир"))
        assertFalse(p.contains("{n}"))
        assertFalse(p.contains("{topics}"))
    }

    @Test
    fun `ritual prompt for a plan result uses its items and normalized topics`() {
        val r = VneshneePlan.plan(4, listOf(" наука "), 1.0)
        val p = VneshneePlan.ritualPrompt(r)
        assertTrue(p.startsWith("Прочти 4 "))
        assertTrue(p.endsWith("по темам: наука."))
    }

    @Test
    fun `a custom template gets both placeholders filled`() {
        val p = VneshneePlan.ritualPrompt(2, listOf("ИИ"), "Новости ({n}) — {topics} — {topics}")
        assertEquals("Новости (2) — ИИ — ИИ", p)
    }

    @Test
    fun `ritual prompt with no topics falls back to defaults`() {
        val p = VneshneePlan.ritualPrompt(1, emptyList())
        for (t in VneshneePlan.DEFAULT_TOPICS) assertTrue(p.contains(t))
    }
}
