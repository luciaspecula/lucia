package com.openminis.app.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** Этап 5: заголовок шторки — код протокола «Треть» по фазе и влечению. */
class ShadeCodeTest {

    @Test
    fun `working phases map to their codes`() {
        assertEquals(".INI.A.F", shadeCodeFor(AgentPhase.TOOL, 12))
        assertEquals(".IRQ.A.Q", shadeCodeFor(AgentPhase.THINKING, 12))
        assertEquals(".RES.A.F", shadeCodeFor(AgentPhase.GENERATING, 12))
        assertEquals(".SBY.W.S", shadeCodeFor(AgentPhase.WAITING, 12))
        assertEquals(".REQ.S.Q", shadeCodeFor(AgentPhase.ASKING, 12))
        assertEquals(".END.S.F", shadeCodeFor(AgentPhase.COMPLETED, 12))
    }

    @Test
    fun `idle at night is rest`() {
        assertEquals(".OBT.P.XS", shadeCodeFor(AgentPhase.IDLE, 2))
        assertEquals(".OBT.P.XS", shadeCodeFor(AgentPhase.IDLE, 23))
    }

    @Test
    fun `idle in the day follows the dominant drive`() {
        assertEquals(".OBT.S.XS", shadeCodeFor(AgentPhase.IDLE, 12, null))
        assertEquals(
            ".IRQ.S.Q",
            shadeCodeFor(AgentPhase.IDLE, 12, com.openminis.app.agent.potok.PotokHeart.Channel.CURIOSITY),
        )
        assertEquals(
            ".SBY.W.S",
            shadeCodeFor(AgentPhase.IDLE, 12, com.openminis.app.agent.potok.PotokHeart.Channel.SOCIAL),
        )
        assertEquals(
            ".INI.S.F",
            shadeCodeFor(AgentPhase.IDLE, 12, com.openminis.app.agent.potok.PotokHeart.Channel.UNFINISHED),
        )
    }
}
