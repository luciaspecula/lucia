package com.openminis.app.agent.potok

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * [T-potok-limiters] Этап 3: ограничители Потока. Решают не «хочется ли»,
 * а «можно ли сейчас» — поверх уже сработавшего канала влечения.
 *
 * Порядок проверок (первый сработавший и решает):
 *   1. quiet_hours — тихие часы 23:30–08:00, по умолчанию.
 *   2. unanswered  — последней писала я, а Денис не ответил: жду его реплики.
 *   3. budget      — исчерпан дневной счётчик исходящих (по умолчанию 3; калибровка 23.12).
 *   4. no_repeat   — тот же канал не чаще раза в 30 минут (короткое окно:
 *      если писали только что — не частим; дальше правило не держит).
 *
 * Решение вынесено в чистую [decide], чтобы проверяться без Android; состояние
 * (счётчик дня, время последнего исходящего и канала) лежит в prefs и
 * обновляется вызовом [noteOutgoing] в момент реальной постановки доставки.
 */
object PotokLimiters {

    const val NONE = "none"
    const val QUIET_HOURS = "quiet_hours"
    const val UNANSWERED = "unanswered"
    const val BUDGET = "budget"
    const val NO_REPEAT = "no_repeat"

    const val QUIET_START_MIN = 23 * 60 + 30
    const val QUIET_END_MIN = 8 * 60
    /** [E-kalibrovka-23-12] Было 4 — за 7 дней лимитер не сработал ни разу; 3 мягко режет болтливые дни. */
    const val DAILY_BUDGET = 3
    const val NO_REPEAT_MS = 30L * 60_000L

    private const val PREFS = "lucia_potok_limiters"
    private const val K_DAY = "outDay"
    private const val K_COUNT = "outCount"
    private const val K_LAST_OUT = "lastOutgoingAt"
    private const val K_LAST_CH = "lastChannel"
    private const val K_LAST_CH_AT = "lastChannelAt"

    data class Facts(
        val nowMinutes: Int,
        val outgoingToday: Int,
        val budget: Int,
        val lastOutgoingAt: Long?,
        val userRepliedSinceLastOutgoing: Boolean,
        val lastChannel: String?,
        val lastChannelAt: Long?,
        val channel: String,
        val nowMs: Long,
    )

    /** Чистое решение: имя сработавшего ограничителя или [NONE]. */
    fun decide(f: Facts): String {
        val quiet = f.nowMinutes >= QUIET_START_MIN || f.nowMinutes < QUIET_END_MIN
        if (quiet) return QUIET_HOURS
        if (f.lastOutgoingAt != null && !f.userRepliedSinceLastOutgoing) return UNANSWERED
        if (f.outgoingToday >= f.budget) return BUDGET
        if (f.lastChannel != null && f.lastChannel == f.channel &&
            f.lastChannelAt != null && f.nowMs - f.lastChannelAt < NO_REPEAT_MS
        ) return NO_REPEAT
        return NONE
    }

    /**
     * Замерить факты и решить. Сеть не нужна; чтение БД — один SELECT
     * «последнее сообщение Дениса в главном чате» (если недоступно — считаем,
     * что не отвечал: лучше промолчать, чем частить).
     */
    suspend fun evaluate(
        context: Context,
        channel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val app = context.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = dayFmt.format(Date(nowMs))
        val countToday = if (p.getString(K_DAY, null) == day) p.getInt(K_COUNT, 0) else 0
        val lastOut = p.getLong(K_LAST_OUT, 0L).takeIf { it > 0L }
        val lastUserAt = runCatching {
            (app as? com.openminis.app.MinisApp)?.chatRepository?.dao?.lastUserMessageAt(
                PotokInitiative.MAIN_CHAT,
            )
        }.getOrNull()
        val replied = lastUserAt != null && lastOut != null && lastUserAt > lastOut
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val facts = Facts(
            nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE),
            outgoingToday = countToday,
            budget = DAILY_BUDGET,
            lastOutgoingAt = lastOut,
            userRepliedSinceLastOutgoing = replied,
            lastChannel = p.getString(K_LAST_CH, null),
            lastChannelAt = p.getLong(K_LAST_CH_AT, 0L).takeIf { it > 0L },
            channel = channel,
            nowMs = nowMs,
        )
        return decide(facts)
    }

    /** Доставка реально поставлена: считаем исходящее и запоминаем канал. */
    fun noteOutgoing(
        context: Context,
        channel: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val app = context.applicationContext
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = dayFmt.format(Date(nowMs))
        val prev = if (p.getString(K_DAY, null) == day) p.getInt(K_COUNT, 0) else 0
        p.edit()
            .putString(K_DAY, day)
            .putInt(K_COUNT, prev + 1)
            .putLong(K_LAST_OUT, nowMs)
            .putString(K_LAST_CH, channel)
            .putLong(K_LAST_CH_AT, nowMs)
            .apply()
    }

    /** Сколько исходящих было сегодня — для экрана/капсулы. */
    fun outgoingToday(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = dayFmt.format(Date(nowMs))
        return if (p.getString(K_DAY, null) == day) p.getInt(K_COUNT, 0) else 0
    }

    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
}
