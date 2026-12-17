package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.scheduled.ScheduledRepeatMode
import com.openminis.app.scheduled.ScheduledTargetMode
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskManager
import com.openminis.app.scheduled.ScheduledTriggerKind
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * [T-potok-escalation] Этап 7: эскалация к System Two.
 *
 * System One (правила v0) отвечает числом и уверенностью: `simple = true` —
 * «всё ясно, действуй», `simple = false` — пограничный случай (значение влечения
 * в 0.05 от порога). В пограничном случае решение отдаётся «большой» Люсе:
 * один короткий ход с ТЗ (канал, p, жанр), который решает — писать или нет.
 *
 * Бюджет: 0 = без ограничений (решение Дениса 15.12); если задан > 0 —
 * считаем эскалации за сутки. Исход каждой эскалации — строкой в журнал
 * (`action=escalate`, `out=queued|budget|duplicate`).
 */
object PotokEscalation {

    const val UNLIMITED = 0
    const val ESCALATION_LABEL = "Поток: эскалация"

    private const val PREFS = "lucia_potok_escalation"
    private const val K_DAY = "day"
    private const val K_COUNT = "count"
    private const val K_BUDGET = "budgetPerDay"

    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    /** Чистое решение: эскалировать? [budgetPerDay] ≤ 0 — без ограничений. */
    fun shouldEscalate(simple: Boolean, budgetPerDay: Int, usedToday: Int): Boolean =
        !simple && (budgetPerDay <= 0 || usedToday < budgetPerDay)

    /** ТЗ для System Two: что известно, что решить, какой ответ ждём. */
    fun brief(
        channel: PotokHeart.Channel,
        p: Double,
        genre: SystemOne.Genre,
        drives: String,
    ): String =
        "Поток: System One не уверен, стоит ли писать Денису первой. " +
            "Канал: ${channel.name.lowercase(Locale.US)}, p=${"%.2f".format(Locale.US, p)}, " +
            "предполагаемый жанр: ${genre.ru}. Состояние влечений: $drives. " +
            "Реши сама: если писать уместно — сочини короткое тёплое послание от первого лица " +
            "Люси по-русски, 2–4 предложения, живым голосом, без канцелярита, не упоминая Поток, " +
            "влечения и механику. Если писать не стоит — выведи ровно одно слово: NO_REPLY."

    fun budgetPerDay(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(K_BUDGET, UNLIMITED)

    fun setBudgetPerDay(context: Context, value: Int) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(K_BUDGET, value.coerceAtLeast(0)).apply()
    }

    /** Сколько эскалаций было сегодня. */
    fun usedToday(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = dayFmt.format(Date(nowMs))
        return if (p.getString(K_DAY, null) == day) p.getInt(K_COUNT, 0) else 0
    }

    private fun noteUsed(context: Context, nowMs: Long) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = dayFmt.format(Date(nowMs))
        val prev = if (p.getString(K_DAY, null) == day) p.getInt(K_COUNT, 0) else 0
        p.edit().putString(K_DAY, day).putInt(K_COUNT, prev + 1).apply()
    }

    /**
     * Эскалация по сработавшему каналу: проверить бюджет, поставить задачу
     * в главный чат и записать исход в журнал. Возвращает исход.
     */
    fun escalate(
        context: Context,
        channel: PotokHeart.Channel,
        probe: SystemOne.Probe,
        drives: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val app = context.applicationContext
        val used = usedToday(app, nowMs)
        val budget = budgetPerDay(app)
        if (!shouldEscalate(probe.simple, budget, used)) {
            PotokJournal.note(
                app, "эскалация к System Two", probe.pSay,
                source = "rules", limiter = "budget_escalation", action = "nothing",
            )
            return "budget"
        }
        val task = ScheduledTask(
            label = ESCALATION_LABEL,
            timeOfDayHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            timeOfDayMinute = Calendar.getInstance().get(Calendar.MINUTE),
            repeatMode = ScheduledRepeatMode.ONCE,
            prompt = brief(channel, probe.pSay, probe.genre, drives),
            targetMode = ScheduledTargetMode.AppendToSession(PotokInitiative.MAIN_CHAT),
            triggerKind = ScheduledTriggerKind.AFTER,
            delaySec = 60L,
            anchorMs = nowMs,
        )
        val created = ScheduledTaskManager(app).create(task)
        noteUsed(app, nowMs)
        PotokTechLog.line(app, "эскалация", drives, "задача ${created.id}, канал ${channel.name}")
        PotokJournal.note(
            app, "эскалация к System Two", probe.pSay,
            source = "rules", limiter = "none", action = "escalate",
            outcome = "queued:${channel.name.lowercase(Locale.US)}:${probe.genre.name.lowercase(Locale.US)}",
        )
        PotokLimiters.noteOutgoing(app, channel.name, nowMs)
        return "queued"
    }
}
