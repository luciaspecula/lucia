package com.openminis.app.notification

import com.openminis.app.data.db.ChatSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [t19-session-notifications] У каждого чата — свой переключатель системных
 * уведомлений. Здесь проверяем то, что легко потерять при рефакторинге:
 *
 * - колонка `notifications_muted` в сущности (по умолчанию 0 — уведомления ВКЛ,
 *   старые чаты ведут себя как раньше);
 * - гейты в двух местах, которые постят уведомления от имени чата:
 *   [BackgroundTaskNotifier] (завершение фонового хода, включая scheduled-запуски)
 *   и [UserAskNotifier] (вопрос user_ask из этого чата);
 * - проводка гейта user_ask из MinisApp и пункт меню в списке чатов.
 *
 * Решение о подавлении живёт внутри корутин с Context/Room, поэтому, как и в
 * [SubAgentNotificationSuppressionTest], проверяем правило + исходники.
 */
class SessionNotificationsMutedTest {

    private val main = File("src/main/java/com/openminis/app")

    private fun source(rel: String): String {
        val f = File(main, rel)
        assertTrue("$rel not found (cwd=${File(".").absolutePath})", f.isFile)
        return f.readText()
    }

    @Test
    fun `new chats default to notifications on`() {
        val s = ChatSessionEntity(id = "s", modelId = "m", createdAt = 0, updatedAt = 0)
        assertEquals(0, s.notificationsMuted)
    }

    @Test
    fun `entity declares the muted column`() {
        val text = source("data/db/ChatSessionEntity.kt")
        assertTrue(text.contains("notifications_muted"))
        assertTrue(text.contains("val notificationsMuted: Int = 0"))
    }

    @Test
    fun `completion notifier skips a muted chat and returns`() {
        val text = source("notification/BackgroundTaskNotifier.kt")
        val idx = text.indexOf("session?.notificationsMuted == 1")
        assertTrue("muted-session guard is gone", idx >= 0)
        val after = text.substring(idx, minOf(idx + 400, text.length))
        assertTrue("the guard no longer aborts the notification", after.contains("return@launch"))
    }

    @Test
    fun `user ask notifier gates posting on the chat's switch`() {
        val text = source("notification/UserAskNotifier.kt")
        assertTrue("sessionMuted hook missing", text.contains("var sessionMuted: suspend (String) -> Boolean"))
        assertTrue("muted check not used in sync", text.contains("if (sessionMuted(a.sessionId))"))
        // Muted question is recorded as notified, so the next trip to the
        // background does not re-alert for it.
        assertTrue(text.contains("UserAskCenter.markNotified(a.requestId, i)"))
    }

    @Test
    fun `MinisApp wires the mute lookup`() {
        val text = source("MinisApp.kt")
        assertTrue(text.contains("UserAskNotifier.sessionMuted = "))
        assertTrue(text.contains("isSessionNotificationsMuted("))
    }

    @Test
    fun `mute toggle in session list menu is present`() {
        val text = source("ui/sessions/SessionListScreen.kt")
        assertTrue(text.contains("R.string.sessionlist_notifications_disable"))
        assertTrue(text.contains("R.string.sessionlist_notifications_enable"))
        assertTrue(text.contains("onNotificationsToggle(session.id)"))
        val vm = source("ui/sessions/SessionListViewModel.kt")
        assertTrue(vm.contains("fun toggleSessionNotifications("))
    }

    @Test
    fun `DAO update does not reorder the chat list`() {
        val text = source("data/db/ChatDao.kt")
        val idx = text.indexOf("UPDATE sessions SET notifications_muted")
        assertTrue("DAO update for notifications_muted missing", idx >= 0)
        val stmt = text.substring(idx, text.indexOf('\n', idx))
        assertFalse(
            "toggle must not touch updated_at — it would reorder the list",
            stmt.contains("updated_at"),
        )
    }

    @Test
    fun `backup round-trips the switch`() {
        assertTrue(source("backup/BackupExporter.kt").contains("\"notificationsMuted\""))
        assertTrue(source("backup/BackupRecordMapper.kt").contains("notificationsMuted = if (s.bool(\"notificationsMuted\") == true) 1 else 0"))
    }
}
