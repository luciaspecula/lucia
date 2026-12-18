package com.openminis.app.provider

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-image-stubs] Картинки старше последнего хода — ссылка + описание, не пиксели. */
class ImageStubsTest {

    private fun user(text: String, vararg parts: AgentContentPart) =
        LLMMessage(role = LLMMessage.Role.USER, content = text, contentParts = parts.toList())

    private fun assistant(text: String, vararg parts: AgentContentPart) =
        LLMMessage(role = LLMMessage.Role.ASSISTANT, content = text, contentParts = parts.toList())

    private fun img(path: String?) = AgentContentPart.ImageData(ByteArray(4), "image/jpeg", linuxPath = path)

    @Test
    fun `placeholder carries path and description when both known`() {
        val s = ImageStubs.placeholder("/var/minis/attachments/uploads/a.jpg", "Скриншот чекбокса")
        assertTrue(s.contains("/var/minis/attachments/uploads/a.jpg"))
        assertTrue(s.contains("Скриншот чекбокса"))
        assertTrue(s.contains("read_image"))
    }

    @Test
    fun `placeholder survives a missing description or path`() {
        val onlyPath = ImageStubs.placeholder("/x/a.jpg", null)
        assertTrue(onlyPath.contains("/x/a.jpg") && onlyPath.contains("read_image"))
        val onlyDesc = ImageStubs.placeholder(null, "просто картинка")
        assertTrue(onlyDesc.contains("просто картинка"))
        assertFalse(onlyDesc.contains("read_image"))
        assertEquals("[image]", ImageStubs.placeholder(null, null))
    }

    @Test
    fun `last user turn skips assistant, tool results and reminders`() {
        val msgs = listOf(
            user("старое"),
            assistant("ответ"),
            user("", AgentContentPart.ToolResult("t1", "read_image", "ok")),
            user("<system-reminder>заметка</system-reminder>"),
            user("новое"),
            assistant("ответ 2"),
        )
        assertEquals(4, ImageStubs.lastUserTurnIndex(msgs))
    }

    @Test
    fun `a user message with only an image counts as a turn`() {
        val msgs = listOf(
            user("первое"),
            assistant("ответ"),
            user("", img("/p/a.jpg")),
        )
        assertEquals(2, ImageStubs.lastUserTurnIndex(msgs))
    }

    @Test
    fun `images before the last user turn become stubs, current turn keeps pixels`() {
        val old = user("смотри", img("/p/old.jpg"))
        val cur = user("вот ещё", img("/p/new.jpg"))
        val msgs = listOf(old, assistant("вижу"), cur)
        val out = ImageStubs.apply(msgs) { if (it == "/p/old.jpg") "старый скриншот" else null }

        val oldParts = out[0].contentParts
        assertTrue(oldParts.none { it is AgentContentPart.ImageData })
        assertTrue(out[0].imageParts.isEmpty())
        val stub = oldParts.filterIsInstance<AgentContentPart.Text>().single()
        assertTrue(stub.text.contains("/p/old.jpg"))
        assertTrue(stub.text.contains("старый скриншот"))

        val curParts = out[2].contentParts
        assertTrue(curParts.any { it is AgentContentPart.ImageData })
    }

    @Test
    fun `tool result images are stubbed into their content, other tools untouched`() {
        val toolImg = AgentContentPart.ToolResult(
            "t2", "browser_use", "screenshot taken",
            imageData = ByteArray(4), imageMimeType = "image/png", imageLinuxPath = "/p/shot.png",
        )
        val toolText = AgentContentPart.ToolResult("t3", "shell_execute", "ls output")
        val msgs = listOf(
            assistant("", toolImg, toolText),
            user("дальше"),
        )
        val out = ImageStubs.apply(msgs) { null }
        val parts = out[0].contentParts
        val stubbed = parts[0] as AgentContentPart.ToolResult
        assertEquals(null, stubbed.imageData)
        assertEquals("screenshot taken", stubbed.content.substringBefore("\n[image:").trim())
        assertTrue(stubbed.content.contains("/p/shot.png"))
        assertEquals(toolText, parts[1])
    }

    @Test
    fun `nothing to stub returns the same list instance`() {
        val msgs = listOf(user("привет"), assistant("и тебе"))
        assertSame(msgs, ImageStubs.apply(msgs))
    }
}
