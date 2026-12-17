package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Этап 6, v0: вкусовой профиль и раскладка «входящие / архив». */
class VneshneeTasteTest {

    @Test
    fun `signals move the weight and clamp 0 to 1`() {
        var w = VneshneeTaste.defaultWeights()
        w = VneshneeTaste.apply(w, "космос", VneshneeTaste.Signal.OPENED)
        assertEquals(0.55, VneshneeTaste.score(w, "космос"), 1e-9)
        w = VneshneeTaste.apply(w, "космос", VneshneeTaste.Signal.KEPT)
        assertEquals(0.75, VneshneeTaste.score(w, "космос"), 1e-9)
        repeat(20) { w = VneshneeTaste.apply(w, "космос", VneshneeTaste.Signal.KEPT) }
        assertEquals(1.0, VneshneeTaste.score(w, "космос"), 1e-9)
        repeat(40) { w = VneshneeTaste.apply(w, "космос", VneshneeTaste.Signal.IGNORED) }
        assertEquals(0.0, VneshneeTaste.score(w, "космос"), 1e-9)
    }

    @Test
    fun `an unknown topic sits at the threshold`() {
        val w = VneshneeTaste.defaultWeights()
        assertEquals(0.5, VneshneeTaste.score(w, "неизвестно"), 1e-9)
        assertFalse(VneshneeTaste.isInteresting(w, "неизвестно"))
        assertFalse(VneshneeTaste.isInteresting(w, null))
    }

    @Test
    fun `the topic is guessed from the title`() {
        assertEquals("археология", VneshneeTaste.topicFor("Археология будущего: раскопки в Горках"))
        assertEquals("искусство", VneshneeTaste.topicFor("Новая выставка в музее"))
        assertEquals("космос", VneshneeTaste.topicFor("Телескоп увидел галактику"))
    }

    @Test
    fun `titles are parsed and classified into incoming and archive`() {
        val md = """
            # Внешнее — 2026-12-17

            ## Прочитано по-настоящему

            ### 1. «Археология будущего» — REGIONS.RU, 16.12.2026
            текст

            ### 2. Не открылось
            - что-то
        """.trimIndent()
        val titles = VneshneeInbox.parseTitles(md)
        assertEquals(listOf("«Археология будущего»"), titles)

        var w = VneshneeTaste.defaultWeights()
        repeat(3) { w = VneshneeTaste.apply(w, "археология", VneshneeTaste.Signal.KEPT) }
        val items = VneshneeInbox.classify(w, listOf("Археология будущего", "Климат и погода"))
        assertEquals(2, items.size)
        assertTrue(items[0].interesting)
        assertFalse(items[1].interesting)

        val text = VneshneeInbox.render("2026-12-17", items)
        assertTrue(text.contains("## Входящие (1)"))
        assertTrue(text.contains("## В архив (1)"))
        assertTrue(text.contains("Археология будущего"))
    }
}
