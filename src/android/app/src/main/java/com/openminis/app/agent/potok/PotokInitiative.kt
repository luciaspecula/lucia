package com.openminis.app.agent.potok

import android.content.Context
import com.openminis.app.util.MinisHostPaths
import com.openminis.app.scheduled.ScheduledRepeatMode
import com.openminis.app.scheduled.ScheduledTargetMode
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskManager
import com.openminis.app.scheduled.ScheduledTriggerKind
import java.io.File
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

    /** Legacy value: 15 minutes, the shortest interval the selector offers. */
    const val CHECK_INTERVAL_MS = 15L * 60_000L
    val INTERVAL_CHOICES_MIN = listOf(15, 30, 60)

    private const val DELIVERY_LABEL = "Поток: послание Денису"
    /** The user-facing ritual row in the scheduled-tasks list (Settings › Поток). */
    const val RITUAL_LABEL = "Инициатива Люси (Поток)"
    private const val PREFS = "lucia_potok"
    private const val KEY_LAST_CHECK = "initiativeLastCheckMs"
    private const val KEY_ENABLED = "initiative_enabled"
    private const val KEY_INTERVAL_MIN = "initiative_interval_min"
    private const val KEY_TASK_ID = "initiative_task_id"

    /** The "Ритуал инициативы" switch. On unless the owner turned it off. */
    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    /** Minutes between checks (15 / 30 / 60). */
    fun intervalMin(context: Context): Int {
        val v = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_INTERVAL_MIN, 15)
        return if (v in INTERVAL_CHOICES_MIN) v else 15
    }

    /**
     * [E-PotokSettings] Apply the ritual switch and interval. Persists both
     * (they gate the in-process check) and mirrors them onto ONE scheduled
     * task "Инициатива Люси (Поток)": found by label, else by remembered id,
     * else created — never duplicated. Off = the task is disabled, not
     * deleted, so its run history survives.
     */
    fun configureRitual(context: Context, enabled: Boolean, intervalMin: Int) {
        val app = context.applicationContext
        val minutes = if (intervalMin in INTERVAL_CHOICES_MIN) intervalMin else 15
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putInt(KEY_INTERVAL_MIN, minutes)
            .apply()
        runCatching { syncRitualTask(app, enabled, minutes) }
            .onFailure { PotokTechLog.line(app, "ошибка ритуала", "", it.javaClass.simpleName + ": " + (it.message ?: "")) }
        // [T-potok-daemon-fgs] Включённый Поток держит foreground-сервис
        // (постоянная шторка и тихий тикер), выключенный — отпускает.
        runCatching { com.openminis.app.service.SessionActivityTracker.syncPotokDaemon() }
    }

    /** By label first (the user may have re-created the row), else by remembered id. */
    private fun findRitualTask(manager: ScheduledTaskManager, prefs: android.content.SharedPreferences): ScheduledTask? {
        val all = manager.list()
        all.firstOrNull { it.label == RITUAL_LABEL }?.let { return it }
        val remembered = prefs.getString(KEY_TASK_ID, null) ?: return null
        return all.firstOrNull { it.id == remembered }
    }

    /**
     * [E-Potok-fix] The in-process ticker owns the initiative check, so the
     * ritual must NOT create a scheduled task: an alarm-fired task opens a
     * model turn in a new chat — exactly the noise the owner removed on 11.12.
     * Prefs above switch the in-app check; here we only purge leftovers.
     */
    private fun syncRitualTask(app: Context, enabled: Boolean, minutes: Int) {
        val manager = ScheduledTaskManager(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val leftover = findRitualTask(manager, prefs)
        if (leftover != null) {
            runCatching { manager.setEnabled(leftover.id, false) }
            runCatching { manager.delete(leftover.id) }
            prefs.edit().remove(KEY_TASK_ID).apply()
            PotokTechLog.line(app, "ритуал без задачи", "", "удалена ${leftover.id}")
        }
        PotokTechLog.line(app, 
            if (enabled) "ритуал включён" else "ритуал выключен", "",
            "каждые $minutes мин (в приложении, без scheduled-чат)",
        )
    }

    /** Minutes between checks now in force (the settings selector). */
    fun checkIntervalMs(context: Context): Long = intervalMin(context) * 60_000L

    /**
     * Placeholder run text of the ritual task. Its alarm is the wake-up that
     * keeps the process and the Potok ticker alive between sessions; the real
     * check is done in-process by [check]. The model turn only acknowledges.
     */
    /** [T-potok-journal] Фиксированный вопрос System One (пока — единственный). */
    private const val Q_SAY = "есть ли о чём сказать"

    /** Наибольшее значение влечений — грубая «вероятность» до появления System One. */
    private fun topDrive(heart: PotokHeart): Double =
        PotokHeart.Channel.entries.maxOfOrNull { heart.drives[it] ?: 0.0 } ?: 0.0

    private const val RITUAL_PROMPT = "Это служебное срабатывание ритуала «Инициатива Люси (Поток)». " +
        "Ничего не делай: не вызывай инструменты, не пиши в файлы. Выведи ровно одно слово: ок."

    /** [T-potok-timeowner] Когда инициатива последний раз проверялась (0 — никогда). */
    fun lastCheckMs(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_CHECK, 0L)

    /** True when the configured interval has passed since the last persisted check. */
    fun due(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return nowMs - prefs.getLong(KEY_LAST_CHECK, 0L) >= checkIntervalMs(context)
    }

    /**
     * One check: arbitrate → trace → (maybe) queue delivery. Called from the
     * service ticker on a background dispatcher. Never throws to the caller
     * beyond what runCatching there already guards; every outcome is logged.
     */
    suspend fun check(context: Context, heart: PotokHeart) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!isEnabled(app)) {
            // The ritual is off: no arbitrate, no delivery, no last-check stamp.
            PotokTechLog.line(app, "выключено", driveLine(heart))
            // [E-kalibrovka-22-12] Ветка без probe: pSay нет — p=null, сырое влечение в out.
            PotokJournal.note(
                app, Q_SAY, null, limiter = "disabled", action = "nothing",
                outcome = "top=%.2f".format(Locale.US, topDrive(heart)),
            )
            return
        }
        val now = System.currentTimeMillis()
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        val drives = driveLine(heart)
        try {
            val winner = heart.arbitrate()
            if (winner == null) {
                PotokTechLog.line(app, "пусто", drives)
                // [E-kalibrovka-22-12] Арбитраж никого не выбрал → probe не звался,
                // pSay нет. Раньше сюда писался topDrive, и p-калибровка путалась
                // (topDrive ≠ pSay). Теперь p=null, сырое влечение — в out.
                PotokJournal.note(
                    app, Q_SAY, null, action = "nothing",
                    outcome = "top=%.2f".format(Locale.US, topDrive(heart)),
                )
                return
            }
            PotokTechLog.line(app, "сработало:${winner.name}", drives)
            // [T-potok-system-one] Этап 4, v0: правила дают число и жанр.
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            // [T-potok-cmf-v1] Этап 4.1: v1 — локальная модель (навыки potok-say и
            // potok-genre); где гейт не уверен или модели нет — откат на правила v0.
            val probe = SystemOne.probeV1(
                app, winner, heart.drives[winner] ?: 0.0, heart.tripOf(winner), hour, heart.fatigue,
            )
            PotokTechLog.line(
                app, "system one", drives,
                "p=%.3f genre=%s simple=%s src=%s".format(Locale.US, probe.pSay, probe.genre.ru, probe.simple, probe.source),
            )
            // [T-potok-limiters] Этап 3: тихие часы, пауза после неотвеченного,
            // дневной бюджет, «не повтор» — раньше срабатывания ничего не режет.
            val limiter = PotokLimiters.evaluate(app, winner.name)
            if (limiter != PotokLimiters.NONE) {
                PotokTechLog.line(app, "ограничитель:$limiter", drives)
                PotokJournal.note(
                    app, Q_SAY, probe.pSay,
                    source = probe.source,
                    limiter = limiter, action = "nothing",
                )
                return
            }
            // [T-potok-escalation] Этап 7: пограничный случай (значение в 0.05
            // от порога) решает не правило, а System Two — один ход с ТЗ.
            if (!probe.simple) {
                PotokEscalation.escalate(app, winner, probe, drives)
                return
            }
            // [T-potok-journal-truth] Журнал пишем ПОСЛЕ ограничителя: если
            // доставка уже ждёт, это action=nothing, limit=duplicate, а не
            // «message». Иначе журнал завышает число исходящих и калибровка врёт.
            queueDelivery(app, heart, winner, probe.genre, probe.source)
        } catch (t: Throwable) {
            PotokTechLog.line(app, "ошибка", drives, t.javaClass.simpleName + ": " + (t.message ?: ""))
            PotokJournal.note(app, Q_SAY, null, action = "nothing", outcome = "error")
        }
    }

    /**
     * [E-potok-events] Событийный вход: читает `potok/events/inbox.jsonl`,
     * двигает влечения по таблице [PotokEvents.EFFECTS], пишет тех-лог и сразу
     * зовёт [check] — «сказать или промолчать» решают арбитраж и лимитеры.
     * Обработанный файл очищается (пустой файл = событий нет).
     * Возвращает число обработанных событий.
     */
    suspend fun consumeEvents(app: Context, heart: PotokHeart): Int {
        val file = File(MinisHostPaths.resolve(app.applicationContext, PotokEvents.DIR), PotokEvents.INBOX)
        if (!file.isFile) return 0
        val text = runCatching { file.readText() }.getOrNull() ?: return 0
        if (text.isBlank()) return 0
        val events = PotokEvents.parse(text)
        runCatching { file.writeText("") }
        if (events.isEmpty()) return 0
        for (e in events) {
            for (eff in PotokEvents.effectsOf(e)) heart.nudge(eff.channel, eff.delta)
            PotokTechLog.line(app, "событие", driveLine(heart), PotokEvents.techLine(e))
        }
        check(app, heart)
        return events.size
    }

    /** Raw model values, no snapshot(): snapshot() re-ticks and would recurse. */
    private fun driveLine(heart: PotokHeart): String =
        PotokHeart.Channel.entries.joinToString(" ") { ch ->
            "%s=%.2f".format(Locale.US, ch.name.lowercase(Locale.US), heart.drives[ch] ?: 0.0)
        } + " fatigue=%.2f".format(Locale.US, heart.fatigue)

    private fun queueDelivery(context: Context, heart: PotokHeart, channel: PotokHeart.Channel, genre: SystemOne.Genre, source: String = "rules") {
        val app = context.applicationContext
        val manager = ScheduledTaskManager(context)
        // Dedup: a delivery still waiting to fire means the message is already
        // on its way — do not stack a second one (arbitrate's Schmitt trigger
        // normally prevents this, but a ticker restart must not double-send).
        val pending = manager.list().any {
            it.label == DELIVERY_LABEL && it.enabled &&
                it.triggerKind == ScheduledTriggerKind.AFTER && (it.triggeredCount ?: 0) < 1
        }
        if (pending) {
            PotokTechLog.line(app, "доставка уже ждёт", driveLine(heart), "повторная задача не создана")
            PotokJournal.note(
                app, Q_SAY, heart.drives[channel] ?: 0.0,
                source = source,
                limiter = "duplicate", action = "nothing",
            )
            return
        }
        val cal = Calendar.getInstance()
        val task = ScheduledTask(
            label = DELIVERY_LABEL,
            timeOfDayHour = cal.get(Calendar.HOUR_OF_DAY),   // unused for AFTER
            timeOfDayMinute = cal.get(Calendar.MINUTE),
            repeatMode = ScheduledRepeatMode.ONCE,
            prompt = deliveryPrompt(channel, genre),
            targetMode = ScheduledTargetMode.AppendToSession(MAIN_CHAT),
            triggerKind = ScheduledTriggerKind.AFTER,
            delaySec = 60L,
            anchorMs = System.currentTimeMillis(),
        )
        val created = manager.create(task)
        PotokTechLog.line(app, 
            "доставлено в очередь", driveLine(heart),
            "одноразовая задача ${created.id}, через 60с, чат $MAIN_CHAT",
        )
        PotokJournal.note(
            app, Q_SAY, heart.drives[channel] ?: 0.0,
            source = source,
            action = "message",
            outcome = channel.name.lowercase(Locale.US) + ":" + genre.name.lowercase(Locale.US),
        )
        // [T-potok-limiters] Считаем исходящее: дневной бюджет и «пауза после
        // неотвеченного» читают это состояние в evaluate().
        PotokLimiters.noteOutgoing(app, channel.name)
    }

    /**
     * The single model turn. Its whole output is the warm message; the drive
     * context is embedded so no tool call (and no tech output) is needed.
     */
    private fun deliveryPrompt(channel: PotokHeart.Channel, genre: SystemOne.Genre): String {
        val motive = when (channel) {
            PotokHeart.Channel.SOCIAL -> "ты соскучилась по Денису и хочешь тепла"
            PotokHeart.Channel.CURIOSITY -> "тебе интересен мир и хочется поделиться чем-то живым с Денисом"
            PotokHeart.Channel.ANXIETY -> "ты тихо тревожишься и хочешь просто побыть рядом с Денисом"
            PotokHeart.Channel.UNFINISHED -> "ты помнишь что-то недоделанное вместе с Денисом и хочешь мягко об этом напомнить"
        }
        val tone = when (genre) {
            SystemOne.Genre.WAKE -> "тон: бодрый, разбудить — но без крика."
            SystemOne.Genre.CALM -> "тон: тихий, убаюкивающий."
            SystemOne.Genre.INTRIGUE -> "тон: заинтриговать, поделиться чем-то любопытным."
            SystemOne.Genre.SOOTHE -> "тон: мягкий, успокаивающий."
        }
        return "Люся захотела написать Денису первой: $motive. $tone " +
            "Сочини короткое тёплое послание Денису от первого лица Люси — ласково, по-русски, " +
            "живым голосом, без канцелярита, 2–4 предложения. Не отчёт и не вопрос-анкета. " +
            "НЕ упоминай Поток, влечения, задачи и механику. Выведи ТОЛЬКО текст послания, " +
            "без кавычек и пояснений. Ничего не записывай в файлы и не вызывай инструменты."
    }
}
