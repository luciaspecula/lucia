package com.openminis.app.agent.potok

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Этап 7: кому решать пограничный случай и когда бюджет молчит. */
class PotokEscalationTest {

    @Test
    fun `only an uncertain probe escalates`() {
        assertTrue(PotokEscalation.shouldEscalate(simple = false, budgetPerDay = 0, usedToday = 0))
        assertFalse(PotokEscalation.shouldEscalate(simple = true, budgetPerDay = 0, usedToday = 0))
    }

    @Test
    fun `budget zero means unlimited`() {
        assertTrue(PotokEscalation.shouldEscalate(simple = false, budgetPerDay = 0, usedToday = 99))
    }

    @Test
    fun `a positive budget caps escalations per day`() {
        assertTrue(PotokEscalation.shouldEscalate(simple = false, budgetPerDay = 2, usedToday = 1))
        assertFalse(PotokEscalation.shouldEscalate(simple = false, budgetPerDay = 2, usedToday = 2))
    }

    @Test
    fun `the brief carries the channel, p and the no-reply escape`() {
        val b = PotokEscalation.brief(
            PotokHeart.Channel.SOCIAL, 0.57, SystemOne.Genre.CALM, "social=0.57",
        )
        assertTrue(b.contains("social"))
        assertTrue(b.contains("0.57"))
        assertTrue(b.contains("убаюкать"))
        assertTrue(b.contains("NO_REPLY"))
    }
}
