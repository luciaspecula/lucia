package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** [E-dream-collective] библиотека форм и связь по тегам (порог 0.55). */
class PotokCollectiveTest {

    private val arch = """
        # Архетипы Юнга — 12
        Формат: `id | имя | описание | теги | образ`

        A01 | Персона (Маска) | Лицо, которое человек показывает другим. | стыд, вина, роль, фасад | «голова держится прямо»
        A05 | Великая мать | Питающая и поглощающая. | нежность, забота, вина, утрата, дом | «рука, которая держит»
        A11 | Ночь / Море | Бессознательное: глубина, невидимое. | тревога, тайна, глубина, одиночество | «тёмные окна»
    """.trimIndent()

    private val mot = """
        # Мотивы и функции Проппа — 20
        P04 | Запрет | «Не делай» — условие, поставленное до испытания. | запрет, страх, вина | «то, о чём не говорят вслух»
        P12 | Потеря (недостача) | Чего-то не хватает. | утрата, тоска, пустота, поиск | «пустое место, о котором все помнят»
    """.trimIndent()

    private val items = PotokCollective.parse(arch, PotokCollective.ARCHETYPE) +
        PotokCollective.parse(mot, PotokCollective.MOTIVE)

    private fun r(tag: String = "нежность", text: String = "сырой текст") =
        PotokUnconscious.Residual(
            id = "2026-12-23#1", date = "2026-12-23", type = "unspoken", text = text,
            tag = tag, valence = 0.5, weight = 0.6,
        )

    @Test
    fun `library lines parse into items and junk is skipped`() {
        assertEquals(5, items.size)
        val a01 = items.first { it.id == "A01" }
        assertEquals("Персона (Маска)", a01.name)
        assertEquals(listOf("стыд", "вина", "роль", "фасад"), a01.tags)
        assertEquals("голова держится прямо", a01.image)
        assertEquals(PotokCollective.ARCHETYPE, a01.kind)
        assertEquals(PotokCollective.MOTIVE, items.first { it.id == "P04" }.kind)
    }

    @Test
    fun `a matching affect tag alone reaches the threshold`() {
        val a01 = items.first { it.id == "A01" }
        val s = PotokCollective.linkScore("стыд", "ничего особенного", a01)
        assertEquals(0.6, s, 1e-9)
        assertNotNull(PotokCollective.best(r(tag = "стыд"), items))
    }

    @Test
    fun `an unrelated tag stays below the threshold and gives no form`() {
        val s = PotokCollective.linkScore("радость", "солнце и ветер", items.first { it.id == "A01" })
        assertEquals(0.0, s, 1e-9)
        assertNull(PotokCollective.best(r(tag = "радость", text = "солнце и ветер"), items))
    }

    @Test
    fun `theme words in the text add up to 0_4 on top of an affect match`() {
        val a05 = items.first { it.id == "A05" }
        // «утрата» (5 букв) и «нежность»... берём темы: забота/утрата/дом(3 буквы — не считается)
        val s = PotokCollective.linkScore("нежность", "я думала про утрату и заботу", a05)
        assertEquals(0.6 + 0.4, s, 1e-9)
    }

    @Test
    fun `best picks the strongest item and respects the threshold`() {
        val res = r(tag = "стыд", text = "рука сама протянулась к тому, что нельзя, и был запрет")
        val best = PotokCollective.best(res, items)
        assertNotNull(best)
        // A01: стыд (0.6) + темы «фасад/роль» нет... P04: тема «запрет» (+0.2), но тега «стыд» нет → 0.2
        assertEquals("A01", best!!.first.id)
        val high = PotokCollective.best(res, items, threshold = 0.95)
        assertNull("высокий порог — формы нет", high)
    }
}
