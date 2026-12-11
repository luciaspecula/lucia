package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.util.MinisHostPaths
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Lucia: суточный технический дневник Потока.
 *
 * Denis asked (11.12) that the machinery of the initiative ritual — checks,
 * "empty / fired / delivered / error", drive values — never opens a chat.
 * It goes here instead: one markdown file per day under
 * /var/minis/shared/lyusya/potok/tech-YYYY-MM-DD.md. A new day means a new
 * file, which IS the daily reset; files older than [KEEP_DAYS] are removed
 * when the day rolls over. The warm message itself never lands here — it is
 * composed and delivered to the main chat by [PotokInitiative].
 *
 * Appends are tiny and serialized on a single background thread, so a tick
 * never touches the disk on the caller's thread and lines never interleave.
 * Every failure is swallowed: a debug log must not be able to kill a tick.
 */
object PotokTechLog {

    private const val DIR = "/var/minis/shared/lyusya/potok"
    private const val KEEP_DAYS = 7L
    private const val PREFIX = "tech-"
    private const val SUFFIX = ".md"

    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "potok-tech-log").apply { isDaemon = true }
    }
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** Last day we pruned for, so rollover cleanup runs once a day, not per line. */
    @Volatile private var prunedDay: String? = null

    /**
     * One trace line: timestamp | event | drive values | optional detail.
     * [drives] is the formatted "curiosity=… anxiety=…" string; callers pass
     * the raw model values (NOT snapshot(), which would re-tick the heart).
     */
    fun line(context: Context, event: String, drives: String, detail: String? = null) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val day = dayFmt.format(Date(now))
        val stamp = timeFmt.format(Date(now))
        val text = buildString {
            append(stamp).append(" | ").append(event).append(" | ").append(drives)
            if (!detail.isNullOrBlank()) append(" | ").append(detail)
            append('\n')
        }
        writer.execute {
            runCatching {
                // [T-lucia-minis-paths] resolve through filesDir/minis-global:
                // the Linux path does not exist from the app process, and the
                // silent failure here is exactly why this log looked empty.
                val dir = MinisHostPaths.resolve(app, DIR)
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, PREFIX + day + SUFFIX)
                val fresh = !f.exists()
                FileWriter(f, true).use { w ->
                    if (fresh) w.write("# Поток — технический след за $day (обнуляется ежедневно)\n\n")
                    w.write(text)
                }
                if (prunedDay != day) {
                    prunedDay = day
                    prune(dir, now)
                }
            }
        }
    }

    /** Drop day-files older than KEEP_DAYS. Filename date first, mtime fallback. */
    private fun prune(dir: File, now: Long) {
        val cutoff = now - KEEP_DAYS * 24L * 3_600_000L
        dir.listFiles { f ->
            f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX)
        }?.forEach { f ->
            val datePart = f.name.removePrefix(PREFIX).removeSuffix(SUFFIX)
            val ms = runCatching { dayFmt.parse(datePart)?.time }.getOrNull() ?: f.lastModified()
            if (ms < cutoff) runCatching { f.delete() }
        }
    }
}
