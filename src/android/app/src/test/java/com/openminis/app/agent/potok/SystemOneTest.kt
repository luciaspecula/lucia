package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Этап 4, v0: System One на правилах — фиксированные вопросы числами. */
class SystemOneTest {

    @Test
    fun `pSay is half at the trip line and rises above it`() {
        val atTrip = SystemOne.probe(PotokHeart.Channel.CURIOSITY, 0.58, 0.58, 12)
        assertEquals(0.5, atTrip.pSay, 1e-9)
        val above = SystemOne.probe(PotokHeart.Channel.CURIOSITY, 0.79, 0.58, 12)
        assertTrue(above.pSay > 0.5 && above.pSay < 1.0)
        val top = SystemOne.probe(PotokHeart.Channel.CURIOSITY, 1.0, 0.58, 12)
        assertEquals(1.0, top.pSay, 1e-9)
    }

    @Test
    fun `pSay falls below half under the trip line`() {
        val below = SystemOne.probe(PotokHeart.Channel.SOCIAL, 0.29, 0.58, 12)
        assertTrue(below.pSay < 0.5)
        val zero = SystemOne.probe(PotokHeart.Channel.SOCIAL, 0.0, 0.58, 12)
        assertEquals(0.0, zero.pSay, 1e-9)
    }

    @Test
    fun `genre follows the channel and the hour`() {
        assertEquals(SystemOne.Genre.INTRIGUE, SystemOne.probe(PotokHeart.Channel.CURIOSITY, 0.6, 0.58, 14).genre)
        assertEquals(SystemOne.Genre.SOOTHE, SystemOne.probe(PotokHeart.Channel.ANXIETY, 0.6, 0.6, 14).genre)
        assertEquals(SystemOne.Genre.WAKE, SystemOne.probe(PotokHeart.Channel.UNFINISHED, 0.6, 0.62, 14).genre)
        // Социальное: утром — разбудить, днём и вечером — убаюкать.
        assertEquals(SystemOne.Genre.WAKE, SystemOne.probe(PotokHeart.Channel.SOCIAL, 0.6, 0.55, 8).genre)
        assertEquals(SystemOne.Genre.CALM, SystemOne.probe(PotokHeart.Channel.SOCIAL, 0.6, 0.55, 15).genre)
    }

    @Test
    fun `a confident hit is simple, a borderline one is not`() {
        assertTrue(SystemOne.probe(PotokHeart.Channel.CURIOSITY, 0.70, 0.58, 12).simple)
        assertFalse(SystemOne.probe(PotokHeart.Channel.CURIOSITY, 0.60, 0.58, 12).simple)
    }

    // ── [T-potok-cmf-v1] v1 на локальной модели ─────────────────────────────

    @Test
    fun `word grades cover the scale and match the dataset generator`() {
        assertEquals("почти отсутствует", SystemOne.levelWord(0.10))
        assertEquals("слабый", SystemOne.levelWord(0.30))
        assertEquals("умеренный", SystemOne.levelWord(0.50))
        assertEquals("сильный", SystemOne.levelWord(0.60))
        assertEquals("очень сильный", SystemOne.levelWord(0.80))
        assertEquals("на пределе", SystemOne.levelWord(0.90))
        assertEquals("утро", SystemOne.todWord(9))
        assertEquals("день", SystemOne.todWord(14))
        assertEquals("вечер", SystemOne.todWord(19))
        assertEquals("ночь", SystemOne.todWord(2))
        assertEquals("почти нет", SystemOne.fatigueWord(0.1))
        assertEquals("небольшая", SystemOne.fatigueWord(0.3))
        assertEquals("заметная", SystemOne.fatigueWord(0.5))
        assertEquals("сильная", SystemOne.fatigueWord(0.7))
    }

    @Test
    fun `situation text has no digits and follows the template`() {
        val s = SystemOne.situationText(PotokHeart.Channel.SOCIAL, 0.78, 9, 0.3)
        assertEquals("Канал «социальное». Сила влечения: очень сильный. Сейчас утро. Усталость: небольшая.", s)
        assertTrue(s.none { it.isDigit() })
    }

    private fun verdict(
        label: String,
        action: String = "local",
        confidence: Double = 0.9,
        probs: Map<String, Double> = emptyMap(),
    ) = CmfDecision.Verdict(label, confidence, action, probs)

    @Test
    fun `a local say verdict gives its probability and a definite answer`() {
        val p = SystemOne.probeModel(
            PotokHeart.Channel.SOCIAL, 0.78, 0.55, 9, 0.3,
            askSay = { verdict("say", probs = mapOf("say" to 0.93, "silent" to 0.02, "wait" to 0.05)) },
            askGenre = { verdict("wake") },
        )
        assertEquals(0.93, p.pSay, 1e-9)
        assertTrue(p.simple)
        assertEquals(SystemOne.Genre.WAKE, p.genre)
        assertEquals("cmf", p.source)
    }

    @Test
    fun `a wait verdict means escalation and a silent one low pSay`() {
        val wait = SystemOne.probeModel(
            PotokHeart.Channel.SOCIAL, 0.57, 0.55, 9, 0.3,
            askSay = { verdict("wait", probs = mapOf("wait" to 0.7, "say" to 0.2, "silent" to 0.1)) },
            askGenre = { null },
        )
        assertFalse(wait.simple)
        assertEquals(0.2, wait.pSay, 1e-9)

        val silent = SystemOne.probeModel(
            PotokHeart.Channel.SOCIAL, 0.2, 0.55, 9, 0.3,
            askSay = { verdict("silent", probs = mapOf("silent" to 0.95, "say" to 0.02, "wait" to 0.03)) },
            askGenre = { verdict("calm") },
        )
        assertEquals(0.02, silent.pSay, 1e-9)
        assertTrue(silent.simple)
        assertEquals(SystemOne.Genre.CALM, silent.genre)
    }

    @Test
    fun `a non-local verdict or a missing model falls back to the rules`() {
        val declined = SystemOne.probeModel(
            PotokHeart.Channel.CURIOSITY, 0.79, 0.58, 12, 0.2,
            askSay = { verdict("silent", action = "abstain", probs = mapOf("silent" to 0.6)) },
            askGenre = { verdict("soothe", action = "abstain") },
        )
        val rules = SystemOne.probe(PotokHeart.Channel.CURIOSITY, 0.79, 0.58, 12)
        assertEquals(rules.pSay, declined.pSay, 1e-9)
        assertEquals(rules.simple, declined.simple)
        assertEquals(rules.genre, declined.genre)
        assertEquals("rules", declined.source)

        val noModel = SystemOne.probeModel(
            PotokHeart.Channel.CURIOSITY, 0.79, 0.58, 12, 0.2,
            askSay = { null }, askGenre = { null },
        )
        assertEquals(rules.pSay, noModel.pSay, 1e-9)
        assertEquals("rules", noModel.source)
    }
}
