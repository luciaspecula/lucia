package com.openminis.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-android-mem-diag] Строка памяти: формат, который читают глазами в логе
 * (`[T-MEM-DIAG] MemDiag …`), и защита от нулевого heap-потолка.
 */
class MemDiagTest {

    @Test
    fun `toLogString prints heap, rss, threads and fds`() {
        val snap = MemDiag.Snapshot(
            javaHeapMB = 120,
            javaHeapMaxMB = 256,
            rssMB = 380,
            peakRssMB = 431,
            vmSizeMB = 12345,
            nativeRawMB = 42,
            threads = 131,
            fds = 359,
        )
        val line = snap.toLogString()
        assertEquals(
            "javaHeapMB=120/256 (46%) rssMB=380 peakRssMB=431 vmSizeMB=12345 nativeRawMB=42 threads=131 fd=359",
            line,
        )
    }

    @Test
    fun `toLogString does not divide by a zero max heap`() {
        val snap = MemDiag.Snapshot(1, 0, 1, 1, 1, 1, 1, 1)
        assertTrue(snap.toLogString().contains("javaHeapMB=1/0 (0%)"))
    }

    @Test
    fun `snapshot does not throw when proc files are missing`() {
        // JVM (host unit test) не имеет /proc/self — поля просто -1, без исключения.
        val snap = MemDiag.snapshot()
        assertTrue("threads >= -1", snap.threads >= -1)
        assertTrue("fds >= -1", snap.fds >= -1)
        assertTrue(snap.toLogString().startsWith("javaHeapMB="))
    }
}
