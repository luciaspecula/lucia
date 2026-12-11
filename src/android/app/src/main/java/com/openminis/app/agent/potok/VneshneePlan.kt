package com.openminis.app.agent.potok

import android.content.Context
import org.json.JSONArray

/**
 * [E-Vneshnee] Чистая логика «форточки новостей»: сколько внешних сигналов
 * Люся читает за день и по каким темам. Здесь нет ни Compose, ни ввода-вывода,
 * кроме [VneshneePrefs] (SharedPreferences "lucia_vneshnee").
 *
 * Идея согласована с Денисом: лимит в день — это верхняя планка против
 * думскролла; внутри лимита объём ведёт текущее любопытство Потока.
 */
object VneshneePlan {

    /** Сколько сигналов прочесть, даже когда любопытство на нуле. */
    const val MIN_ITEMS = 1
    const val MIN_LIMIT = 1
    const val MAX_LIMIT = 20
    const val DEFAULT_LIMIT = 5

    /** Практический потолок числа тем — чтобы список не рос бесконечно. */
    const val MAX_TOPICS = 30

    /** Темы по умолчанию: пользователь и Люся могут пополнять список. */
    val DEFAULT_TOPICS: List<String> = listOf("ИИ и агенты", "наука", "мир", "рынок/деньги")

    /** {n} — число сигналов, {topics} — темы через запятую. */
    const val DEFAULT_PROMPT_TEMPLATE = "Прочти {n} сигналов по темам: {topics}."

    data class VneshneePlanResult(
        val itemsToRead: Int,
        val topics: List<String>,
    )

    /**
     * План на текущий ритуал.
     *
     * [curiosity] — 0..1 (вне диапазона обрезается). itemsToRead =
     * min(limit, ceil(curiosity * limit)), но не меньше [MIN_ITEMS]:
     * при curiosity = 0 формула даёт 0, а нулевой интерес означал бы, что
     * «форточка» закрылась сама — выключение это явное решение пользователя
     * (тумблер enabled), а не следствие усталого Потока. Так что нуль
     * любопытства читается как «один сигнал и довольно».
     *
     * Темы — все включённые, без ротации: пустой список означает «ещё не
     * настраивали» и падает обратно на [DEFAULT_TOPICS]. limit тоже
     * обрезается до 1..[MAX_LIMIT].
     */
    fun plan(limit: Int, topics: List<String>, curiosity: Double): VneshneePlanResult {
        val lim = limit.coerceIn(MIN_LIMIT, MAX_LIMIT)
        val c = if (curiosity.isNaN()) 0.0 else curiosity.coerceIn(0.0, 1.0)
        val byCuriosity = Math.ceil(c * lim).toInt()
        val items = minOf(lim, maxOf(MIN_ITEMS, byCuriosity))
        return VneshneePlanResult(itemsToRead = items, topics = normalizeTopics(topics))
    }

    /** Строка для промпта ритуала: «прочти N сигналов по темам: …». */
    fun ritualPrompt(
        itemsToRead: Int,
        topics: List<String>,
        template: String = DEFAULT_PROMPT_TEMPLATE,
    ): String = template
        .replace("{n}", itemsToRead.toString())
        .replace("{topics}", normalizeTopics(topics).joinToString(", "))

    fun ritualPrompt(result: VneshneePlanResult, template: String = DEFAULT_PROMPT_TEMPLATE): String =
        ritualPrompt(result.itemsToRead, result.topics, template)

    /**
     * Чистка списка тем: обрезка пробелов, без пустых, без повторов
     * (без учёта регистра), не больше [MAX_TOPICS]. Пустой результат —
     * [DEFAULT_TOPICS].
     */
    fun normalizeTopics(topics: List<String>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (raw in topics) {
            val t = raw.trim()
            if (t.isEmpty() || !seen.add(t.lowercase())) continue
            out.add(t)
            if (out.size == MAX_TOPICS) break
        }
        return if (out.isEmpty()) DEFAULT_TOPICS else out
    }
}

/**
 * Prefs «Внешнего» (файл [PREFS]).
 *
 * | ключ       | тип    | default                    |
 * |------------|--------|----------------------------|
 * | enabled    | bool   | true                       |
 * | limit_per_day | int | 5 (1..20)                  |
 * | topics     | String | JSON-массив; отсутствие → [VneshneePlan.DEFAULT_TOPICS] |
 */
object VneshneePrefs {
    const val PREFS = "lucia_vneshnee"
    const val KEY_ENABLED = "enabled"
    const val KEY_LIMIT_PER_DAY = "limit_per_day"
    const val KEY_TOPICS = "topics"

    data class Config(
        val enabled: Boolean = true,
        val limitPerDay: Int = VneshneePlan.DEFAULT_LIMIT,
        val topics: List<String> = VneshneePlan.DEFAULT_TOPICS,
    )

    fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(context: Context): Config {
        val p = prefs(context)
        val stored = p.getString(KEY_TOPICS, null)
        val topics = if (stored.isNullOrBlank()) {
            VneshneePlan.DEFAULT_TOPICS
        } else {
            try {
                val arr = JSONArray(stored)
                List(arr.length()) { i -> arr.optString(i, "") }
            } catch (_: Exception) {
                VneshneePlan.DEFAULT_TOPICS
            }
        }
        return Config(
            enabled = p.getBoolean(KEY_ENABLED, true),
            limitPerDay = p.getInt(KEY_LIMIT_PER_DAY, VneshneePlan.DEFAULT_LIMIT)
                .coerceIn(VneshneePlan.MIN_LIMIT, VneshneePlan.MAX_LIMIT),
            topics = VneshneePlan.normalizeTopics(topics),
        )
    }

    fun save(context: Context, cfg: Config) {
        val arr = JSONArray()
        for (t in VneshneePlan.normalizeTopics(cfg.topics)) arr.put(t)
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, cfg.enabled)
            .putInt(KEY_LIMIT_PER_DAY, cfg.limitPerDay.coerceIn(VneshneePlan.MIN_LIMIT, VneshneePlan.MAX_LIMIT))
            .putString(KEY_TOPICS, arr.toString())
            .apply()
    }
}
