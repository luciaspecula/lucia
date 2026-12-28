package com.openminis.app.logging

import java.util.TimeZone

/**
 * [T-android-jankdiag] Cheap wall-clock stamp for the log hot path.
 *
 * AppLogger formatted every line with two SimpleDateFormats (date + time) on
 * the calling thread. On 25.12 at 15:46 the main thread spent 1.98 s inside
 * SimpleDateFormat.format -> DecimalFormat -> ICU while streaming (DEBUG SSE
 * deltas are logged at up to ~1500 lines/min). Same "yyyy-MM-dd" and
 * "HH:mm:ss.SSS" output, but in plain integer arithmetic: no ICU, no
 * formatter, no Date. The zone offset is refreshed at most once a minute.
 */
internal object LogStamp {
    class Stamp(val date: String, val time: String)

    private const val DAY_MS = 86_400_000L
    private var offsetMs = 0
    private var offsetCheckedAt = Long.MIN_VALUE / 2

    fun of(nowMs: Long): Stamp {
        if (nowMs - offsetCheckedAt > 60_000L || nowMs < offsetCheckedAt) {
            offsetMs = TimeZone.getDefault().getOffset(nowMs)
            offsetCheckedAt = nowMs
        }
        val local = nowMs + offsetMs
        val day = Math.floorDiv(local, DAY_MS)
        val msOfDay = (local - day * DAY_MS).toInt()

        // Civil date from days since 1970-01-01 (Hinnant's algorithm).
        val z = day + 719468L
        val era = (if (z >= 0) z else z - 146096L) / 146097L
        val doe = (z - era * 146097L).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era.toInt() * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val year = if (m <= 2) y + 1 else y

        val date = CharArray(10)
        put4(date, 0, year)
        date[4] = '-'
        put2(date, 5, m)
        date[7] = '-'
        put2(date, 8, d)

        val time = CharArray(12)
        put2(time, 0, msOfDay / 3_600_000)
        time[2] = ':'
        put2(time, 3, msOfDay / 60_000 % 60)
        time[5] = ':'
        put2(time, 6, msOfDay / 1000 % 60)
        time[8] = '.'
        put2(time, 9, (msOfDay % 1000) / 10)
        time[11] = ('0' + msOfDay % 10)

        return Stamp(String(date), String(time))
    }

    private fun put2(buf: CharArray, at: Int, v: Int) {
        buf[at] = '0' + v / 10
        buf[at + 1] = '0' + v % 10
    }

    private fun put4(buf: CharArray, at: Int, v: Int) {
        buf[at] = '0' + v / 1000 % 10
        buf[at + 1] = '0' + v / 100 % 10
        buf[at + 2] = '0' + v / 10 % 10
        buf[at + 3] = '0' + v % 10
    }
}
