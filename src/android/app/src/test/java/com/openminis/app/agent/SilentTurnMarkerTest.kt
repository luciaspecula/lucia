package com.openminis.app.agent

import com.openminis.app.data.model.AgentContentPart
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Маркер молчания: в каком виде он ни придёт, в ленту он не попадает. */
class SilentTurnMarkerTest {

    @Test
    fun `plain markers in any case`() {
        for (t in listOf("NO_REPLY", "no_reply", "No_Reply", " noreply ", "ТИШИНА", "silence")) {
            assertTrue("'$t' is a marker", SilentTurn.isMarker(t))
        }
    }

    @Test
    fun `punctuation and markdown around the marker do not hide it`() {
        for (t in listOf(
            "NO_REPLY.", "NO_REPLY!", "**NO_REPLY**", "_NO_REPLY_", "`NO_REPLY`",
            "\"NO_REPLY\"", "«NO_REPLY»", "> NO_REPLY", ".NO_REPLY", "NO_REPLY…",
        )) {
            assertTrue("'$t' is a marker", SilentTurn.isMarker(t))
        }
    }

    @Test
    fun `repeated markers are still silence`() {
        assertTrue(SilentTurn.isMarker("NO_REPLY. NO_REPLY"))
    }

    @Test
    fun `real text that mentions the marker is not silence`() {
        assertFalse(SilentTurn.isMarker("Я ответила NO_REPLY, потому что нечего было сказать"))
        assertFalse(SilentTurn.isMarker("Ni no_reply здесь не нужен, вот ответ"))
        assertFalse(SilentTurn.isMarker(""))
    }

    @Test
    fun `marker text is dropped even when the turn has tool calls`() {
        val parts = listOf(
            AgentContentPart.Text("NO_REPLY"),
            AgentContentPart.ToolUse(id = "t1", name = "shell", input = JSONObject("{}")),
        )
        val clean = SilentTurn.withoutMarkers(parts)
        assertEquals(1, clean.size)
        assertTrue(clean.single() is AgentContentPart.ToolUse)
        // ...а обычный текст остаётся.
        val mixed = listOf(
            AgentContentPart.Text("Готово, файл на месте."),
            AgentContentPart.ToolUse(id = "t2", name = "shell", input = JSONObject("{}")),
        )
        assertEquals(2, SilentTurn.withoutMarkers(mixed).size)
    }

    @Test
    fun `marker prefixes are hidden while the model is still streaming`() {
        for (t in listOf("NO_", "NO_REP", "NO_REPLY", "**NO_REP", ".NO_")) {
            assertTrue("'$t' looks like a marker start", SilentTurn.isMarkerPrefix(t))
        }
        // Обычный текст, начинающийся с N, прятать нельзя.
        for (t in listOf("Not sure yet", "Норм, сейчас", "Ничего не нашлось", "N", "NO")) {
            assertFalse("'$t' is real text", SilentTurn.isMarkerPrefix(t))
        }
        assertFalse(SilentTurn.isMarkerPrefix(""))
    }

    @Test
    fun `a marker on its own line inside an answer is dropped`() {
        assertEquals("Готово.", SilentTurn.stripMarkerLines("Готово.\n\nNO_REPLY"))
        assertEquals("Готово.", SilentTurn.stripMarkerLines("NO_REPLY\nГотово.\n**NO_REPLY**"))
        assertEquals("", SilentTurn.stripMarkerLines("NO_REPLY"))
        assertEquals("Обычный текст.\n\nВторая строка.", SilentTurn.stripMarkerLines("Обычный текст.\n\nВторая строка."))
    }

    @Test
    fun `withoutMarkers strips marker lines but keeps the rest`() {
        val parts = listOf(
            AgentContentPart.Text("Готово.\nNO_REPLY"),
            AgentContentPart.ToolUse(id = "t3", name = "shell", input = JSONObject("{}")),
        )
        val clean = SilentTurn.withoutMarkers(parts)
        assertEquals(2, clean.size)
        assertEquals("Готово.", (clean[0] as AgentContentPart.Text).text)
        val onlyMarker = SilentTurn.withoutMarkers(listOf(AgentContentPart.Text("NO_REPLY.")))
        assertTrue(onlyMarker.isEmpty())
    }
}
