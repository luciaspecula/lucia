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
        /** [T-potok-cmf-v1] Кто ответил: "rules" (v0) или "cmf" (локальная модель). */
        val source: String = "rules",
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

    // ── [T-potok-cmf-v1] Этап 4.1: System One v1 на локальной модели ──────────

    const val SKILL_SAY = "potok-say"
    const val SKILL_GENRE = "potok-genre"

    /**
     * [T-potok-cmf-v1] «Ситуация» словами — без цифр. Ровно тот же формат, что
     * в датасете (tools/potok-say/gen_train_words.py): цифры энкодер не
     * сравнивает (числовой навык учился на 76%), а слова — на 88.6% (и 99.7%
     * на принятых гейтом).
     */
    fun situationText(
        channel: PotokHeart.Channel,
        value: Double,
        hourOfDay: Int,
        fatigue: Double,
    ): String =
        "Канал «${channelRu(channel)}». Сила влечения: ${levelWord(value)}. " +
            "Сейчас ${todWord(hourOfDay)}. Усталость: ${fatigueWord(fatigue)}."

    fun channelRu(channel: PotokHeart.Channel): String = when (channel) {
        PotokHeart.Channel.CURIOSITY -> "любопытство"
        PotokHeart.Channel.ANXIETY -> "тревога"
        PotokHeart.Channel.SOCIAL -> "социальное"
        PotokHeart.Channel.UNFINISHED -> "незаконченное"
    }

    /** Абсолютная шкала силы влечения (не относительно порога канала). */
    fun levelWord(v: Double): String = when {
        v < 0.20 -> "почти отсутствует"
        v < 0.40 -> "слабый"
        v < 0.55 -> "умеренный"
        v < 0.70 -> "сильный"
        v < 0.85 -> "очень сильный"
        else -> "на пределе"
    }

    fun todWord(hourOfDay: Int): String = when (hourOfDay) {
        in 5..11 -> "утро"
        in 12..16 -> "день"
        in 17..22 -> "вечер"
        else -> "ночь"
    }

    fun fatigueWord(fatigue: Double): String = when {
        fatigue < 0.25 -> "почти нет"
        fatigue < 0.45 -> "небольшая"
        fatigue < 0.65 -> "заметная"
        else -> "сильная"
    }

    private fun genreOf(label: String): Genre? = when (label) {
        "wake" -> Genre.WAKE
        "calm" -> Genre.CALM
        "intrigue" -> Genre.INTRIGUE
        "soothe" -> Genre.SOOTHE
        else -> null
    }

    /**
     * v1: сначала пробуем модель; её ответ принимается только при
     * [CmfDecision.Verdict.action] == "local" (гейт уверен). Иначе — откат на
     * правила v0, по каждой половине отдельно (жанр и «есть ли о чём сказать»
     * независимы). Чистая: ответы модели приходят лямбдами (тесты).
     */
    fun probeModel(
        channel: PotokHeart.Channel,
        value: Double,
        trip: Double,
        hourOfDay: Int,
        fatigue: Double,
        askSay: (String) -> CmfDecision.Verdict?,
        askGenre: (String) -> CmfDecision.Verdict?,
    ): Probe {
        val base = probe(channel, value, trip, hourOfDay)
        val text = situationText(channel, value, hourOfDay, fatigue)

        val sayV = askSay(text)?.takeIf { it.action == "local" && it.label.isNotEmpty() }
        val pSay: Double
        val simple: Boolean
        if (sayV == null) {
            pSay = base.pSay
            simple = base.simple
        } else {
            pSay = sayV.probabilities["say"] ?: when (sayV.label) {
                "say" -> sayV.confidence
                "silent" -> 1.0 - sayV.confidence
                else -> 0.5
            }
            simple = sayV.label != "wait"
        }

        val genreV = askGenre(text)?.takeIf { it.action == "local" }
        val genre = genreOf(genreV?.label ?: "") ?: base.genre

        val usedModel = sayV != null || genreV != null
        return Probe(round3(pSay.coerceIn(0.0, 1.0)), genre, simple, if (usedModel) "cmf" else "rules")
    }

    /** Боевой v1: если модель недоступна — ровно v0. */
    fun probeV1(
        context: android.content.Context,
        channel: PotokHeart.Channel,
        value: Double,
        trip: Double,
        hourOfDay: Int,
        fatigue: Double,
    ): Probe {
        if (!CmfDecision.isAvailable(context)) return probe(channel, value, trip, hourOfDay)
        return probeModel(channel, value, trip, hourOfDay, fatigue,
            askSay = { CmfDecision.decide(context, SKILL_SAY, it) },
            askGenre = { CmfDecision.decide(context, SKILL_GENRE, it) },
        )
    }
}
