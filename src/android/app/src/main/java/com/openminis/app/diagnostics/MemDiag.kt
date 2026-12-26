package com.openminis.app.diagnostics

import java.io.File

/**
 * [T-android-mem-diag] Периодическая строка памяти в общий лог приложения.
 *
 * Зачем: memwatch снаружи (из песочницы) видит только RSS/PSS по /proc — и
 * показал «качели» 130–430 МБ без роста. Чтобы понять, *что* скачет, нужен
 * взгляд изнутри процесса: Java-heap (Runtime), RSS и пик RSS (ядро), число
 * потоков и открытых fd. Всё это читается дёшево (Runtime + один маленький
 * /proc/self/status + листинг /proc/self/fd) — раз в минуту безопасно.
 *
 * Строка пишется через [println], как и [HangDetector]'s `[T-HANG-DIAG]`: stdout
 * приложения уходит в дневной `minis-YYYY-MM-DD.log` и виден в debug.logs.read.
 *
 * Формат:
 *   `[T-MEM-DIAG] MemDiag javaHeapMB=120/256 (46%) rssMB=380 peakRssMB=431 vmSizeMB=… nativeRawMB=… threads=131 fd=359`
 *
 * [MemDiag.snapshot] — чистые чтения без Android-зависимостей (кроме
 * MemorySnapshot, который сам ловит ошибки) → тестируется JVM-тестом.
 */
object MemDiag {

    private const val TAG = "[T-MEM-DIAG]"
    private const val INTERVAL_MS = 60_000L

    @Volatile
    private var lastAtMs: Long = 0L

    /** Вызывается из тика [HangDetector] (раз в ~секунду); пишет не чаще раза в минуту. */
    fun maybeLog(nowUptimeMs: Long) {
        if (nowUptimeMs - lastAtMs < INTERVAL_MS) return
        lastAtMs = nowUptimeMs
        log()
    }

    /** Безусловный замер + строка в лог. */
    fun log() {
        runCatching { println("$TAG MemDiag ${snapshot().toLogString()}") }
    }

    data class Snapshot(
        val javaHeapMB: Long,
        val javaHeapMaxMB: Long,
        val rssMB: Long,
        val peakRssMB: Long,
        val vmSizeMB: Long,
        val nativeRawMB: Long,
        val threads: Int,
        val fds: Int,
    ) {
        fun toLogString(): String {
            val heapPct = if (javaHeapMaxMB > 0) (javaHeapMB * 100 / javaHeapMaxMB) else 0
            return "javaHeapMB=$javaHeapMB/$javaHeapMaxMB (${heapPct}%) " +
                "rssMB=$rssMB peakRssMB=$peakRssMB vmSizeMB=$vmSizeMB nativeRawMB=$nativeRawMB " +
                "threads=$threads fd=$fds"
        }
    }

    fun snapshot(): Snapshot {
        val mem = MemorySnapshot.capture()
        return Snapshot(
            javaHeapMB = mem.javaHeapMB,
            javaHeapMaxMB = mem.javaHeapMaxMB,
            rssMB = mem.rssMB,
            peakRssMB = mem.rssPeakMB,
            vmSizeMB = mem.vmSizeMB,
            nativeRawMB = mem.nativeHeapRawMB,
            threads = readThreads(),
            fds = countFds(),
        )
    }

    /** Потоки из /proc/self/status (`Threads:`); -1, если не прочиталось. */
    private fun readThreads(): Int {
        return try {
            File("/proc/self/status").useLines { lines ->
                for (line in lines) {
                    if (line.startsWith("Threads:")) {
                        return line.filter { it.isDigit() }.toIntOrNull() ?: -1
                    }
                }
            }
            -1
        } catch (_: Throwable) {
            -1
        }
    }

    /** Сколько открытых fd в /proc/self/fd; -1, если недоступно. */
    private fun countFds(): Int = try {
        File("/proc/self/fd").list()?.size ?: -1
    } catch (_: Throwable) {
        -1
    }
}
