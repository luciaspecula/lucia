package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** [T-potok-dream] Поток → сны: конфиг, разбор журнала, блок промпта, feedback. */
class PotokDreamTest {

    private val utc = TimeZone.getTimeZone("UTC")

    // ── Конфиг ───────────────────────────────────────────────────────────

    @Test
    fun `missing config falls back to defaults`() {
        val c = PotokDream.parseConfig(null)
        assertTrue(c.enabled)
        assertTrue(c.promptBlock)
        assertTrue(c.peak)
        assertTrue(c.unspoken)
        assertTrue(c.feedbackEnabled)
        assertEquals(-0.06, c.feedback["social"]!!, 1e-9)
        assertEquals(0.05, c.feedback["curiosity"]!!, 1e-9)
        assertEquals(-0.03, c.feedback["unfinished"]!!, 1e-9)
        assertEquals(0.0, c.feedback["anxiety"]!!, 1e-9)
        assertEquals(0.15, c.maxFeedback, 1e-9)
        assertEquals(c, PotokDream.parseConfig(""))
        assertEquals(c, PotokDream.parseConfig("{битый json"))
    }

    @Test
    fun `full config parses all fields`() {
        val json = """
            {
              "enabled": false,
              "promptBlock": false,
              "peak": false,
              "unspoken": false,
              "feedbackEnabled": false,
              "feedback": {"social": -0.2, "curiosity": 0.1, "unfinished": 0.0, "anxiety": 0.05},
              "maxFeedback": 0.4
            }
        """.trimIndent()
        val c = PotokDream.parseConfig(json)
        assertFalse(c.enabled)
        assertFalse(c.promptBlock)
        assertFalse(c.peak)
        assertFalse(c.unspoken)
        assertFalse(c.feedbackEnabled)
        assertEquals(-0.2, c.feedback["social"]!!, 1e-9)
        assertEquals(0.1, c.feedback["curiosity"]!!, 1e-9)
        assertEquals(0.0, c.feedback["unfinished"]!!, 1e-9)
        assertEquals(0.05, c.feedback["anxiety"]!!, 1e-9)
        assertEquals(0.4, c.maxFeedback, 1e-9)
    }

    @Test
    fun `partial config keeps defaults for omitted fields and feedback keys`() {
        val c = PotokDream.parseConfig("""{"enabled": false, "feedback": {"social": -0.1}}""")
        assertFalse(c.enabled)
        assertTrue(c.promptBlock)
        assertTrue(c.peak)
        assertTrue(c.feedbackEnabled)
        assertEquals(-0.1, c.feedback["social"]!!, 1e-9)
        assertEquals(0.05, c.feedback["curiosity"]!!, 1e-9)
        assertEquals(-0.03, c.feedback["unfinished"]!!, 1e-9)
        assertEquals(0.0, c.feedback["anxiety"]!!, 1e-9)
        assertEquals(0.15, c.maxFeedback, 1e-9)
    }

    @Test
    fun `negative maxFeedback is taken by absolute value`() {
        assertEquals(0.2, PotokDream.parseConfig("""{"maxFeedback": -0.2}""").maxFeedback, 1e-9)
    }

    @Test
    fun `wrong field types fall back to defaults`() {
        val c = PotokDream.parseConfig("""{"enabled": "да", "maxFeedback": "много"}""")
        assertTrue(c.enabled)
        assertEquals(0.15, c.maxFeedback, 1e-9)
    }

    // ── Журнал ───────────────────────────────────────────────────────────

    private val journal = """
        {"ts":1797887585,"q":"есть ли о чём сказать","p":0.982,"src":"rules","limit":"none","action":"nothing","out":"-"}
        мусор
        {"ts":1797888485,"q":"есть ли о чём сказать","p":null,"src":"rules","limit":"none","action":"nothing","out":"-"}
        {"ts":1797889000,"q":"есть ли о чём сказать","p":0.59,"src":"cmf","limit":"quiet_hours","action":"nothing","out":"social:calm"}
        {"ts":1797889385,"q":"есть ли о чём сказать","p":0.51,"src":"rules","limit":"no_repeat","action":"nothing","out":"queued:curiosity:intrigue"}
        {"ts":1797889500,"q":"есть ли о чём сказать","p":0.50,"src":"rules","limit":"disabled","action":"nothing","out":"-"}
        {"ts":1797889900,"q":"есть ли о чём сказать","p":0.48,"src":"rules","limit":"none","action":"message","out":"curiosity:intrigue"}
    """.trimIndent()

    @Test
    fun `journal parser skips broken lines and keeps null p`() {
        val lines = PotokDream.parseJournal(journal)
        assertEquals(6, lines.size)
        assertEquals(1797887585L, lines[0].tsSec)
        assertEquals(0.982, lines[0].p!!, 1e-9)
        assertEquals("rules", lines[0].source)
        assertNull(lines[1].p)
        assertEquals("quiet_hours", lines[2].limit)
        assertEquals("social:calm", lines[2].out)
        assertTrue(PotokDream.parseJournal("").isEmpty())
    }

    @Test
    fun `channel is read from out field`() {
        assertEquals(PotokHeart.Channel.SOCIAL, PotokDream.channelOf("social:calm"))
        assertEquals(PotokHeart.Channel.CURIOSITY, PotokDream.channelOf("queued:curiosity:intrigue"))
        assertEquals(PotokHeart.Channel.ANXIETY, PotokDream.channelOf("ANXIETY"))
        assertEquals(PotokHeart.Channel.UNFINISHED, PotokDream.channelOf("queued:unfinished:soothe"))
        assertNull(PotokDream.channelOf("-"))
        assertNull(PotokDream.channelOf(null))
        assertNull(PotokDream.channelOf("нечто"))
    }

    @Test
    fun `peak of day is the highest p and its channel`() {
        val p = PotokDream.peakOfDay(PotokDream.parseJournal(journal))!!
        assertEquals(0.982, p.value, 1e-9)
        // строка с пиком канала не называет — берём самую громкую с каналом
        assertEquals(PotokHeart.Channel.SOCIAL, p.channel)
    }

    @Test
    fun `peak channel comes from the top line when it names one`() {
        val lines = PotokDream.parseJournal(
            """{"ts":1,"p":0.7,"src":"rules","limit":"none","action":"message","out":"curiosity:intrigue"}
               {"ts":2,"p":0.3,"src":"rules","limit":"none","action":"nothing","out":"social:calm"}""",
        )
        val p = PotokDream.peakOfDay(lines)!!
        assertEquals(0.7, p.value, 1e-9)
        assertEquals(PotokHeart.Channel.CURIOSITY, p.channel)
        assertNull(PotokDream.peakOfDay(emptyList()))
        assertNull(PotokDream.peakOfDay(PotokDream.parseJournal("""{"ts":1,"p":null}""")))
    }

    @Test
    fun `unspoken are nothing decisions stopped by a limiter, max 3, with time`() {
        val lines = PotokDream.parseJournal(journal)
        val u = PotokDream.unspokenOfDay(lines, utc, max = 3)
        // quiet_hours и no_repeat — да; disabled — нет; message — нет
        assertEquals(2, u.size)
        // 1797889000 = 2026-12-21 21:36:40 UTC
        assertEquals("21:36", u[0].time)
        assertEquals(PotokHeart.Channel.SOCIAL, u[0].channel)
        assertEquals("quiet_hours", u[0].limiter)
        assertEquals("21:43", u[1].time)
        assertEquals(PotokHeart.Channel.CURIOSITY, u[1].channel)
        assertEquals("no_repeat", u[1].limiter)
    }

    @Test
    fun `unspoken without a channel still lists the limiter, capped at 3`() {
        val lines = (1..5).map {
            PotokDream.JournalLine(
                tsSec = 1797889000L + it * 60, p = 0.5, source = "rules",
                limit = "quiet_hours", action = "nothing", out = "-",
            )
        }
        val u = PotokDream.unspokenOfDay(lines, utc, max = 3)
        assertEquals(3, u.size)
        assertNull(u[0].channel)
        assertEquals("quiet_hours", u[0].limiter)
    }

    // ── Блок промпта ─────────────────────────────────────────────────────

    private val drives = mapOf(
        PotokHeart.Channel.CURIOSITY to 0.57,
        PotokHeart.Channel.ANXIETY to 0.12,
        PotokHeart.Channel.SOCIAL to 0.59,
        PotokHeart.Channel.UNFINISHED to 0.09,
    )

    @Test
    fun `prompt block matches the agreed format`() {
        val block = PotokDream.promptBlock(
            drives = drives,
            fatigue = 0.46,
            peak = PotokDream.Peak(PotokHeart.Channel.SOCIAL, 0.59),
            peakEnabled = true,
            unspoken = listOf(
                PotokDream.Unspoken("05:13", PotokHeart.Channel.SOCIAL, "quiet_hours"),
                PotokDream.Unspoken("12:40", PotokHeart.Channel.CURIOSITY, "no_repeat"),
            ),
            unspokenEnabled = true,
        )
        val expected = """
            === Поток перед сном ===
            настроение: curiosity=0.57 anxiety=0.12 social=0.59 unfinished=0.09 fatigue=0.46
            доминанта дня: SOCIAL (пик 0.59)
            несказанное: 05:13 SOCIAL (погашено: quiet_hours); 12:40 CURIOSITY (погашено: no_repeat)
        """.trimIndent()
        assertEquals(expected, block)
    }

    @Test
    fun `prompt block omits disabled parts and handles missing channel`() {
        val block = PotokDream.promptBlock(
            drives = drives, fatigue = 0.46,
            peak = PotokDream.Peak(null, 0.59), peakEnabled = true,
            unspoken = listOf(PotokDream.Unspoken("12:40", null, "unanswered")),
            unspokenEnabled = true,
        )
        assertTrue(block.contains("\nдоминанта дня: (пик 0.59)"))
        assertTrue(block.contains("\nнесказанное: 12:40 (погашено: unanswered)"))
        assertFalse(block.contains("SOCIAL"))

        val bare = PotokDream.promptBlock(
            drives = drives, fatigue = 0.46,
            peak = PotokDream.Peak(PotokHeart.Channel.SOCIAL, 0.59), peakEnabled = false,
            unspoken = listOf(PotokDream.Unspoken("12:40", null, "unanswered")), unspokenEnabled = false,
        )
        assertEquals(
            "=== Поток перед сном ===\n" +
                "настроение: curiosity=0.57 anxiety=0.12 social=0.59 unfinished=0.09 fatigue=0.46",
            bare,
        )
    }

    // ── Обратное влияние ─────────────────────────────────────────────────

    @Test
    fun `feedback deltas are clamped by maxFeedback and skip zeroes`() {
        val cfg = PotokDream.Config(
            feedback = mapOf("social" to -0.5, "curiosity" to 0.05, "unfinished" to 0.0, "anxiety" to 0.9),
            maxFeedback = 0.15,
        )
        val d = PotokDream.feedbackDeltas(cfg)
        assertEquals(3, d.size)
        assertEquals(PotokHeart.Channel.SOCIAL to -0.15, d[0])
        assertEquals(PotokHeart.Channel.CURIOSITY to 0.05, d[1])
        assertEquals(PotokHeart.Channel.ANXIETY to 0.15, d[2])
        assertEquals("social-0.15 curiosity+0.05 anxiety+0.15", PotokDream.feedbackText(d))
    }

    @Test
    fun `default feedback is soft and disabled config gives no deltas`() {
        val d = PotokDream.feedbackDeltas(PotokDream.Config())
        assertEquals(3, d.size)
        assertEquals("social-0.06 curiosity+0.05 unfinished-0.03", PotokDream.feedbackText(d))
        assertTrue(PotokDream.feedbackDeltas(PotokDream.Config(enabled = false)).isEmpty())
        assertTrue(PotokDream.feedbackDeltas(PotokDream.Config(feedbackEnabled = false)).isEmpty())
        assertTrue(PotokDream.feedbackDeltas(PotokDream.Config(maxFeedback = 0.0)).isEmpty())
    }

    @Test
    fun `prompt background line forbids machinery words`() {
        assertTrue(PotokDream.PROMPT_BACKGROUND_LINE.contains("«Поток»"))
        assertTrue(PotokDream.PROMPT_BACKGROUND_LINE.contains("«curiosity»"))
        assertTrue(PotokDream.PROMPT_BACKGROUND_LINE.contains("не произноси"))
    }
}
