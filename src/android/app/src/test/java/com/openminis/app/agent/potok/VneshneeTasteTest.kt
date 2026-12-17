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
    fun `items are parsed with url and for-me line, then classified`() {
        val md = """
            # Внешнее — 2026-12-17

            ## Прочитано по-настоящему

            ### 1. «Археология будущего» — REGIONS.RU, 16.12.2026
            https://regions.ru/x

            Текст статьи.
            Для меня: музей про мечту о будущем.

            ### 2. Не открылось
            - что-то
        """.trimIndent()
        val parsed = VneshneeInbox.parseItems(md)
        assertEquals(1, parsed.size)
        assertEquals("«Археология будущего»", parsed[0].title)
        assertEquals("https://regions.ru/x", parsed[0].url)
        assertEquals("музей про мечту о будущем.", parsed[0].forMe)

        var w = VneshneeTaste.defaultWeights()
        repeat(3) { w = VneshneeTaste.apply(w, "археология", VneshneeTaste.Signal.KEPT) }
        val items = VneshneeInbox.classify(w, parsed + VneshneeInbox.Item("Климат и погода", null, 0.0, false, null, null))
        assertEquals(2, items.size)
        assertTrue(items[0].interesting)
        assertEquals("археология", items[0].topic)
        assertFalse(items[1].interesting)

        val text = VneshneeInbox.render("2026-12-17", items)
        assertTrue(text.contains("## Входящие (1)"))
        assertTrue(text.contains("## В архив (1)"))
        assertTrue(text.contains("есть отклик"))

        val arte = VneshneeInbox.artifactText("2026-12-17", items[0])
        assertTrue(arte.contains("Заметка · археология · 2026-12-17"))
        assertTrue(arte.contains("музей про мечту о будущем."))
    }

    @Test
    fun `an item without for-me creates no artifact`() {
        val it0 = VneshneeInbox.classify(
            VneshneeTaste.defaultWeights() + ("археология" to 0.8),
            listOf(VneshneeInbox.Item("Археология будущего", null, 0.0, false, null, null)),
        ).single()
        assertTrue(it0.interesting)
        assertEquals(null, it0.forMe)
    }
}
