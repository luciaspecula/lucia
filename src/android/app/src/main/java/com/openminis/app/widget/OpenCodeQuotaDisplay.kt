package com.openminis.app.widget

import com.openminis.app.data.OpenCodeUsage

/**
 * [T-widget-opencode-quota] Pure model for the 1×1 OpenCode widget.
 *
 * `usedPercents` holds the three windows as reported (rolling, weekly,
 * monthly) — the renderer fills that many vertical stripes. `hoursToAccess`
 * is how many hours until the tightest window resets (ceil); that number is
 * the widget's only text. (Remaining percent was dropped by request.)
 */
data class OpenCodeQuotaSummary(
    val usedPercents: List<Int>,
    val hoursToAccess: Long?,
)

object OpenCodeQuotaDisplay {

    fun summarize(usage: OpenCodeUsage, nowMs: Long): OpenCodeQuotaSummary {
        val windows = listOf(usage.rolling, usage.weekly, usage.monthly)
        val used = windows.map { it.percent.coerceIn(0, 100) }
        var worstIdx = 0
        for (i in used.indices) {
            if (used[i] > used[worstIdx]) worstIdx = i
        }
        val worst = windows[worstIdx]
        val hours = worst.resetsAtMs?.let { resets ->
            val left = resets - nowMs
            if (left <= 0L) 0L else (left + 3_599_999L) / 3_600_000L
        }
        return OpenCodeQuotaSummary(
            usedPercents = used,
            hoursToAccess = hours,
        )
    }
}
