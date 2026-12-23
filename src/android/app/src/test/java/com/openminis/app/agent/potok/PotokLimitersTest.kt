package com.openminis.app.agent.potok

import org.junit.Assert.assertEquals
import org.junit.Test

/** Этап 3: порядок ограничителей Потока. */
class PotokLimitersTest {

    private val noon = 12 * 60

    private fun facts(
        nowMinutes: Int = noon,
        outgoingToday: Int = 0,
        budget: Int = PotokLimiters.DAILY_BUDGET,
        lastOutgoingAt: Long? = null,
        replied: Boolean = true,
        lastChannel: String? = null,
        lastChannelAt: Long? = null,
        channel: String = "SOCIAL",
        nowMs: Long = 1_000_000_000L,
    ) = PotokLimiters.Facts(
        nowMinutes, outgoingToday, budget, lastOutgoingAt, replied,
        lastChannel, lastChannelAt, channel, nowMs,
    )

    @Test
    fun `quiet hours block at night and open in the morning`() {
        assertEquals("quiet_hours", PotokLimiters.decide(facts(nowMinutes = 23 * 60 + 45)))
        assertEquals("quiet_hours", PotokLimiters.decide(facts(nowMinutes = 3 * 60)))
        assertEquals("quiet_hours", PotokLimiters.decide(facts(nowMinutes = 7 * 60 + 59)))
        assertEquals("none", PotokLimiters.decide(facts(nowMinutes = 8 * 60)))
        assertEquals("none", PotokLimiters.decide(facts(nowMinutes = 23 * 60 + 29)))
    }

    @Test
    fun `an unanswered message blocks until Denis replies`() {
        val f = facts(lastOutgoingAt = 500L, replied = false)
        assertEquals("unanswered", PotokLimiters.decide(f))
        assertEquals("none", PotokLimiters.decide(f.copy(userRepliedSinceLastOutgoing = true)))
    }

    @Test
    fun `daily budget is three outgoing by default`() {
        assertEquals("budget", PotokLimiters.decide(facts(outgoingToday = 3)))
        assertEquals("none", PotokLimiters.decide(facts(outgoingToday = 2)))
    }

    @Test
    fun `same channel does not repeat within 30 minutes`() {
        val now = 1_000_000_000L
        val recent = facts(channel = "SOCIAL", lastChannel = "SOCIAL", lastChannelAt = now - 10L * 60_000L, nowMs = now)
        assertEquals("no_repeat", PotokLimiters.decide(recent))
        val other = recent.copy(channel = "CURIOSITY")
        assertEquals("none", PotokLimiters.decide(other))
        val old = recent.copy(lastChannelAt = now - 31L * 60_000L)
        assertEquals("none", PotokLimiters.decide(old))
    }

    @Test
    fun `quiet hours win over everything else`() {
        val f = facts(nowMinutes = 2 * 60, outgoingToday = 99, lastOutgoingAt = 500L, replied = false)
        assertEquals("quiet_hours", PotokLimiters.decide(f))
    }
}
