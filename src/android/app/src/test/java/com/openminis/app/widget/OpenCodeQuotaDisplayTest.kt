package com.openminis.app.widget

import com.openminis.app.data.OpenCodeUsage
import com.openminis.app.data.OpenCodeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [T-widget-opencode-quota] Model behind the 1×1 widget: tightest window + hours. */
class OpenCodeQuotaDisplayTest {

    private fun usage(
        rolling: OpenCodeWindow,
        weekly: OpenCodeWindow,
        monthly: OpenCodeWindow,
    ) = OpenCodeUsage(rolling, weekly, monthly)

    private fun window(percent: Int, resetsAtMs: Long? = null, status: String = "ok") =
        OpenCodeWindow(status = status, percent = percent, resetsAtMs = resetsAtMs)

    @Test
    fun `worst window sets remaining percent`() {
        val now = 1_000_000_000L
        val s = OpenCodeQuotaDisplay.summarize(
            usage(window(0), window(100, now + 3_600_000L, "rate-limited"), window(56)),
            now,
        )
        assertEquals(listOf(0, 100, 56), s.usedPercents)
        assertEquals(0, s.remainingPercent)
        assertEquals(1L, s.hoursToAccess)
    }

    @Test
    fun `remaining is complement of max used`() {
        val s = OpenCodeQuotaDisplay.summarize(
            usage(window(10), window(25), window(56)),
            0L,
        )
        assertEquals(44, s.remainingPercent)
        assertNull(s.hoursToAccess)
    }

    @Test
    fun `hours round up and never go negative`() {
        val now = 10_000_000L
        assertEquals(2L, OpenCodeQuotaDisplay.summarize(usage(window(99, now + 3_600_001L), window(1), window(1)), now).hoursToAccess)
        assertEquals(0L, OpenCodeQuotaDisplay.summarize(usage(window(99, now - 5_000L), window(1), window(1)), now).hoursToAccess)
        assertEquals(1L, OpenCodeQuotaDisplay.summarize(usage(window(99, now + 1L), window(1), window(1)), now).hoursToAccess)
    }
}
