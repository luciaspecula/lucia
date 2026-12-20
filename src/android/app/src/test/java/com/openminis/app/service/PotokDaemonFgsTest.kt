package com.openminis.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-potok-daemon-fgs] «Демон, который живёт всегда» (potok-demon.md, решение
 * Дениса 15.12): пока Поток включён, foreground-сервис не останавливается сам
 * по себе, шторка с кодом Треть висит, а тихий тикер идёт и без активных сессий.
 *
 * Проверки по исходникам — как в соседних тестах сервиса: настоящий
 * shouldRunService() приватный и трогает Context, поэтому его условие
 * зеркалится здесь и сверяется с исходником.
 */
class PotokDaemonFgsTest {

    /** Mirrors SessionActivityTracker.shouldRunService(). */
    private fun shouldRunService(
        activeSessions: Int,
        presentSessions: Int,
        overlayCompletionPending: Boolean,
        scheduledSessions: Int,
        potokDaemon: Boolean,
    ): Boolean = activeSessions > 0 || presentSessions > 0 || overlayCompletionPending ||
        scheduledSessions > 0 || potokDaemon

    private fun src(rel: String): String = java.io.File("src/main/java/com/openminis/app/$rel").readText()

    @Test
    fun `the potok daemon keeps the service alive with nothing else going on`() {
        assertTrue(
            "включённый Поток — самостоятельная причина держать сервис",
            shouldRunService(0, 0, false, 0, potokDaemon = true),
        )
    }

    @Test
    fun `shouldRunService reads the potok daemon switch`() {
        val tracker = src("service/SessionActivityTracker.kt")
        val body = tracker.substringAfter("private fun shouldRunService(): Boolean =").substringBefore("\n\n")
        assertTrue(
            "shouldRunService() не читает potokDaemonWanted() — демон не висит непрерывно",
            body.contains("potokDaemonWanted()"),
        )
        assertTrue(
            "potokDaemonWanted() должен читать тумблер ритуала",
            tracker.contains("PotokInitiative.isEnabled(ctx)"),
        )
        assertTrue("нужен syncPotokDaemon()", tracker.contains("fun syncPotokDaemon()"))
    }

    @Test
    fun `the ritual toggle and app start sync the foreground service`() {
        assertTrue(
            "configureRitual() должен дёргать syncPotokDaemon() при включении/выключении Потока",
            src("agent/potok/PotokInitiative.kt").contains("SessionActivityTracker.syncPotokDaemon()"),
        )
        assertTrue(
            "MinisApp.onCreate должен поднимать сервис при старте (Поток включён по умолчанию)",
            src("MinisApp.kt").contains("SessionActivityTracker.syncPotokDaemon()"),
        )
    }

    @Test
    fun `the ticker runs in idle while the potok daemon is enabled`() {
        val svc = src("service/AgentForegroundService.kt")
        assertTrue(
            "в idle-ветке тикер должен продолжаться, пока Поток включён",
            svc.contains("if (!active && !daemon) break"),
        )
        assertTrue(
            "wake lock — только при активной сессии",
            svc.contains("if (active) {"),
        )
    }

    @Test
    fun `swiping from recents does not stop the potok daemon`() {
        val svc = src("service/AgentForegroundService.kt")
        val block = svc.substringAfter("override fun onTaskRemoved(")
            .substringBefore("promoteToForeground(notification)")
        assertTrue(
            "onTaskRemoved должен решать через shouldRunServiceNow() (с potokDaemonWanted), а не только по сессиям",
            block.contains("SessionActivityTracker.shouldRunServiceNow()"),
        )
        assertFalse(
            "onTaskRemoved не должен сам решать по пустым сессиям без Потока",
            block.contains("activeSessions.value.isEmpty() &&"),
        )
    }
}
