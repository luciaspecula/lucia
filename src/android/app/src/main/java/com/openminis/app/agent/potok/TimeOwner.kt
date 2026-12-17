package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.scheduled.ScheduledTaskManager
import java.util.Calendar
import java.util.Locale

/**
 * [T-potok-timeowner] Этап 2 перепроектирования Потока в демона: единственный
 * владелец времени.
 *
 * Задача — чтобы на вопрос «кто и когда просыпается» отвечало ОДНО место, а не
 * три независимых таймера. Сейчас здесь собраны встроенные ритуалы Потока
 * (сон — DreamPass, инициатива — PotokInitiative) и расписания пользователя
 * (ScheduledTaskManager) — только для чтения: ближайшее событие, список
 * пропущенного, догон.
 *
 * Пропущенное — главное: телефон лежал, процесс убили, приложение открыли
 * утром. Демон обязан догнать то, что должно было случиться (сон после 04:30,
 * проверка инициативы), и оставить в журнале строку с out="missed_fire".
 *
 * Ограничители (тихие часы, бюджет, «не повтор») — этап 3; здесь только
 * место, куда они встанут.
 */
object TimeOwner {

    enum class Kind { DREAM, INITIATIVE, TASK }

    /** Ближайшее событие по времени; [atMs] null — «уже пора» (пропущено). */
    data class Due(
        val kind: Kind,
        val label: String,
        val atMs: Long?,
        val overdue: Boolean,
        val id: String? = null,
    )

    /** Ближайшее из списка; null — список пуст. Чистая, тестируется без Android. */
    internal fun pickNearest(list: List<Due>): Due? =
        list.minByOrNull { it.atMs ?: Long.MAX_VALUE }

    /**
     * Чистое решение о пропущенном — вынесено, чтобы тестировать без
     * Android-контекста. [nowMinutes] — минуты от полуночи локального времени.
     */
    internal fun missedPlan(
        nowMinutes: Int,
        dreamTimeMinutes: Int,
        dreamEnabled: Boolean,
        hasDreamToday: Boolean,
        initEnabled: Boolean,
        initLastCheckMs: Long,
        initIntervalMs: Long,
        nowMs: Long,
    ): List<Kind> {
        val out = ArrayList<Kind>(2)
        if (dreamEnabled && !hasDreamToday && nowMinutes >= dreamTimeMinutes) out += Kind.DREAM
        if (initEnabled && nowMs - initLastCheckMs >= initIntervalMs) out += Kind.INITIATIVE
        return out
    }

    private fun nowMinutes(nowMs: Long): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    /** Что должно было случиться, но не случилось. Пусто — всё под контролем. */
    fun missed(context: Context, nowMs: Long = System.currentTimeMillis()): List<Kind> {
        val app = context.applicationContext
        return runCatching {
            val dreamEnabled = DreamPass.enabled(app)
            val dreamMin = DreamPass.timeMinutes(app) ?: 0
            val hasDream = DreamPass.hasDreamToday(app, nowMs)
            missedPlan(
                nowMinutes = nowMinutes(nowMs),
                dreamTimeMinutes = dreamMin,
                dreamEnabled = dreamEnabled,
                hasDreamToday = hasDream,
                initEnabled = PotokInitiative.isEnabled(app),
                initLastCheckMs = PotokInitiative.lastCheckMs(app),
                initIntervalMs = PotokInitiative.checkIntervalMs(app),
                nowMs = nowMs,
            )
        }.getOrDefault(emptyList())
    }

    /**
     * Догон при первом открытии / холодном старте: выполнить пропущенное и
     * отметить каждый догон в журнале решений строкой out="missed_fire".
     * Никогда не бросает; сбой одной штуки не отменяет остальные.
     */
    suspend fun catchUp(context: Context, nowMs: Long = System.currentTimeMillis()): List<Kind> {
        val app = context.applicationContext
        val due = missed(app, nowMs)
        if (due.isEmpty()) return due
        for (kind in due) {
            when (kind) {
                Kind.DREAM -> {
                    PotokJournal.note(
                        app, "догон: сон", source = "time", limiter = "catch_up",
                        action = "catch_up", outcome = "missed_fire:dream",
                    )
                    runCatching { DreamPass.run(app, nowMs) }
                }
                Kind.INITIATIVE -> {
                    PotokJournal.note(
                        app, "догон: инициатива", source = "time", limiter = "catch_up",
                        action = "catch_up", outcome = "missed_fire:initiative",
                    )
                    runCatching { PotokInitiative.check(app, PotokHeart(app)) }
                }
                // [T-potok-timeowner-tasks] Задачи расписания владелец времени
                // не догоняет: у них свой alarm-приёмник, который сам переносит
                // просроченный слот на now. Догон здесь — двойное срабатывание.
                Kind.TASK -> Unit
            }
        }
        return due
    }

    /**
     * Ближайшее событие времени: сон, инициатива или ближайшая включённая задача
     * расписания. Для экранов/капсулы; ничего не запускает.
     */
    fun nextEvent(context: Context, nowMs: Long = System.currentTimeMillis()): Due? {
        val app = context.applicationContext
        val out = ArrayList<Due>(3)

        if (DreamPass.enabled(app)) {
            val min = DreamPass.timeMinutes(app)
            if (min != null) {
                val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
                cal.set(Calendar.HOUR_OF_DAY, min / 60)
                cal.set(Calendar.MINUTE, min % 60)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                if (cal.timeInMillis <= nowMs) cal.add(Calendar.DAY_OF_YEAR, 1)
                out += Due(Kind.DREAM, "сон", cal.timeInMillis, overdue = false)
            }
        }
        if (PotokInitiative.isEnabled(app)) {
            val at = PotokInitiative.lastCheckMs(app) + PotokInitiative.checkIntervalMs(app)
            out += Due(
                Kind.INITIATIVE, "проверка Потока", at,
                overdue = at <= nowMs,
            )
        }
        // [T-potok-timeowner-tasks] Задачи расписания пользователя — ТОЛЬКО
        // чтение для «кто следующий». Их не будим отсюда: у каждой свой alarm и
        // приёмник (ScheduledTaskAlarmReceiver), а просроченную слот nextTriggerMs
        // сам переносит на now. Догонять такую ещё раз — значит сработать дважды.
        runCatching {
            com.openminis.app.scheduled.ScheduledTaskManager(app).list()
                .mapNotNull { task ->
                    val at = runCatching { task.nextTriggerMs(nowMs) }.getOrNull() ?: return@mapNotNull null
                    Due(
                        kind = Kind.TASK,
                        label = task.label.ifBlank { "задача" },
                        atMs = at,
                        overdue = at <= nowMs,
                        id = task.id,
                    )
                }
                .forEach { out += it }
        }
        return pickNearest(out)
    }

    /** Строка для журнала/капсулы: «через 12 мин — сон» и т.п. */
    fun describe(due: Due, nowMs: Long = System.currentTimeMillis()): String {
        val at = due.atMs ?: return "${due.label}: пора"
        val diffMin = ((at - nowMs) / 60_000L).coerceAtLeast(0)
        val h = diffMin / 60
        val m = diffMin % 60
        val left = if (h > 0) "${h}ч ${m}м" else "${m}м"
        return String.format(Locale.US, "%s через %s", due.label, left)
    }
}
