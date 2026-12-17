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
}
