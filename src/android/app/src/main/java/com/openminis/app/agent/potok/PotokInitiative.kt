package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.scheduled.ScheduledRepeatMode
import com.openminis.app.scheduled.ScheduledTargetMode
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskManager
import com.openminis.app.scheduled.ScheduledTriggerKind
import java.util.Calendar
import java.util.Locale

/**
 * Lucia: the consumer of PotokHeart.arbitrate().
 *
 * Replaces the noisy 30-minute scheduled task "Инициатива Люси (Поток)"
 * (54eb71a9, deleted 11.12): every fire of that loop opened a separate
 * scheduled chat full of INBOX/CONTEXT checks and NO_REPLY — technical
 * noise Denis never wanted to read. Now:
 *
 *  - the CHECK runs in-process, called by the service's Potok ticker
 *    (and once on the busy→idle catch-up edge). No chat is opened for it;
 *  - the TRACE of every check (empty / fired / delivery queued / error,
 *    timestamp, drive values) goes to [PotokTechLog] — a per-day file that
 *    resets daily;
 *  - only when arbitrate() picks a channel do we create ONE one-shot
 *    scheduled task aimed at Denis's main chat. Its single model turn
 *    composes the warm first-person message and outputs nothing else.
 *    That is the only model run and the only thing that reaches a dialog.
 *
 * The old two-step bridge (/root/potok_initiative.sh → compose chat →
 * /root/deliver_initiative.sh) is gone with the loop; deliver_initiative.sh
 * stays on disk so any already-pending one-shot delivery still resolves.
 */
object PotokInitiative {

    /** Denis's main chat — the ONLY dialog an initiative may land in. */
    const val MAIN_CHAT = "bc1357ae-2cdd-4093-875e-fe2b6223482a"

    /** Checks are cheap but not free: at most one arbitrate per 15 minutes. */
    const val CHECK_INTERVAL_MS = 15L * 60_000L

    private const val DELIVERY_LABEL = "Поток: послание Денису"
    private const val PREFS = "lucia_potok"
    private const val KEY_LAST_CHECK = "initiativeLastCheckMs"

    /** True when CHECK_INTERVAL_MS has passed since the last persisted check. */
    fun due(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return nowMs - prefs.getLong(KEY_LAST_CHECK, 0L) >= CHECK_INTERVAL_MS
    }

    /**
     * One check: arbitrate → trace → (maybe) queue delivery. Called from the
     * service ticker on a background dispatcher. Never throws to the caller
     * beyond what runCatching there already guards; every outcome is logged.
     */
    fun check(context: Context, heart: PotokHeart) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        val drives = driveLine(heart)
        try {
            val winner = heart.arbitrate()
            if (winner == null) {
                PotokTechLog.line("пусто", drives)
                return
            }
            PotokTechLog.line("сработало:${winner.name}", drives)
            queueDelivery(app, heart, winner)
        } catch (t: Throwable) {
            PotokTechLog.line("ошибка", drives, t.javaClass.simpleName + ": " + (t.message ?: ""))
        }
    }

    /** Raw model values, no snapshot(): snapshot() re-ticks and would recurse. */
    private fun driveLine(heart: PotokHeart): String =
        PotokHeart.Channel.entries.joinToString(" ") { ch ->
            "%s=%.2f".format(Locale.US, ch.name.lowercase(Locale.US), heart.drives[ch] ?: 0.0)
        } + " fatigue=%.2f".format(Locale.US, heart.fatigue)

    private fun queueDelivery(context: Context, heart: PotokHeart, channel: PotokHeart.Channel) {
        val manager = ScheduledTaskManager(context)
        // Dedup: a delivery still waiting to fire means the message is already
        // on its way — do not stack a second one (arbitrate's Schmitt trigger
        // normally prevents this, but a ticker restart must not double-send).
        val pending = manager.list().any {
            it.label == DELIVERY_LABEL && it.enabled &&
                it.triggerKind == ScheduledTriggerKind.AFTER && (it.triggeredCount ?: 0) < 1
        }
        if (pending) {
            PotokTechLog.line("доставка уже ждёт", driveLine(heart), "повторная задача не создана")
            return
        }
        val cal = Calendar.getInstance()
        val task = ScheduledTask(
            label = DELIVERY_LABEL,
            timeOfDayHour = cal.get(Calendar.HOUR_OF_DAY),   // unused for AFTER
            timeOfDayMinute = cal.get(Calendar.MINUTE),
            repeatMode = ScheduledRepeatMode.ONCE,
            prompt = deliveryPrompt(channel),
            targetMode = ScheduledTargetMode.AppendToSession(MAIN_CHAT),
            triggerKind = ScheduledTriggerKind.AFTER,
            delaySec = 60L,
            anchorMs = System.currentTimeMillis(),
        )
        val created = manager.create(task)
        PotokTechLog.line(
            "доставлено в очередь", driveLine(heart),
            "одноразовая задача ${created.id}, через 60с, чат $MAIN_CHAT",
        )
    }

    /**
     * The single model turn. Its whole output is the warm message; the drive
     * context is embedded so no tool call (and no tech output) is needed.
     */
    private fun deliveryPrompt(channel: PotokHeart.Channel): String {
        val motive = when (channel) {
            PotokHeart.Channel.SOCIAL -> "ты соскучилась по Денису и хочешь тепла"
            PotokHeart.Channel.CURIOSITY -> "тебе интересен мир и хочется поделиться чем-то живым с Денисом"
            PotokHeart.Channel.ANXIETY -> "ты тихо тревожишься и хочешь просто побыть рядом с Денисом"
            PotokHeart.Channel.UNFINISHED -> "ты помнишь что-то недоделанное вместе с Денисом и хочешь мягко об этом напомнить"
        }
        return "Люся захотела написать Денису первой: $motive. " +
            "Сочини короткое тёплое послание Денису от первого лица Люси — ласково, по-русски, " +
            "живым голосом, без канцелярита, 2–4 предложения. Не отчёт и не вопрос-анкета. " +
            "НЕ упоминай Поток, влечения, задачи и механику. Выведи ТОЛЬКО текст послания, " +
            "без кавычек и пояснений. Ничего не записывай в файлы и не вызывай инструменты."
    }
}
