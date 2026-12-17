package com.openminis.app.agent.potok

/**
 * [T-potok-system-one] Этап 4, v0: System One на правилах.
 *
 * Отвечает на фиксированные вопросы числами — чтобы решение можно было
 * записать в журнал и потом калибровать:
 *   - «есть ли о чём сказать?» → pSay (0..1);
 *   - «какой жанр?» → разбудить / убаюкать / заинтриговать / успокоить;
 *   - «это простое или требует System Two?» → simple.
 *
 * Входы — сырые ощущения (влечения PotokHeart), не «тайные пороги»: арбитраж
 * уже выбрал канал, а System One оценивает, насколько уверенно и в какой тон.
 * Вопросы «не повтор» и «уместно ли» решают ограничители (PotokLimiters) —
 * здесь их нет, чтобы не дублировать.
 *
 * v1 заменит правила на локальную модель (infosave/cmf-decision); контракт
 * [Probe] останется тем же, поэтому вызывающий код не изменится.
 */
object SystemOne {

    enum class Genre(val ru: String) {
        WAKE("разбудить"),
        CALM("убаюкать"),
        INTRIGUE("заинтриговать"),
        SOOTHE("успокоить"),
    }

    data class Probe(
        /** Вероятность «есть о чём сказать»: 0.5 — ровно на пороге, 1.0 — далеко за ним. */
        val pSay: Double,
        val genre: Genre,
        /** true — правила справились уверенно; false — пограничный случай, кандидат в System Two. */
        val simple: Boolean,
    )

    /**
     * Чистая проба. [value] — значение канала, [trip] — его порог срабатывания,
     * [hourOfDay] — локальный час 0..23 (жанр «социального» зависит от времени суток).
     */
    fun probe(
        channel: PotokHeart.Channel,
        value: Double,
        trip: Double,
        hourOfDay: Int,
    ): Probe {
        val p = if (value >= trip) {
            val above = if (trip >= 1.0) 1.0 else ((value - trip) / (1.0 - trip)).coerceIn(0.0, 1.0)
            0.5 + 0.5 * above
        } else {
            val below = if (trip <= 0.0) 0.0 else (value / trip).coerceIn(0.0, 1.0)
            0.5 * below
        }
        val genre = when (channel) {
            PotokHeart.Channel.CURIOSITY -> Genre.INTRIGUE
            PotokHeart.Channel.SOCIAL ->
                if (hourOfDay in 5..11) Genre.WAKE else Genre.CALM
            PotokHeart.Channel.ANXIETY -> Genre.SOOTHE
            PotokHeart.Channel.UNFINISHED -> Genre.WAKE
        }
        // Уверенно «да» — заметно выше порога. Впритык — пограничный случай.
        val simple = value - trip >= 0.05
        return Probe(round3(p), genre, simple)
    }

    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0
}
