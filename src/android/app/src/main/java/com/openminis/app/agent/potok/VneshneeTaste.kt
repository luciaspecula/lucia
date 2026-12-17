package com.openminis.app.agent.potok

import java.util.Locale

/**
 * [T-potok-vneshnee-taste] Этап 6, v0: вкусовой профиль «Внешнего» — из
 * поведения, а не из команды «читай про X» (решение 15.12, раздел 7.1).
 *
 * Профиль — это веса тем 0..1 (по умолчанию 0.5 у всех — нейтрально). Сигнал
 * поведения сдвигает вес: открыла (+0.05), процитировала (+0.12), оставила в
 * заметках (+0.20), прошла мимо (−0.04). Вопрос System One «интересно ли это
 * Люсе?» на v0 считается правилом: тема выше порога 0.5 → «входящие», ниже →
 * архив. [PotokLimiters]-стиль: чистая логика здесь, ввод-вывод — в
 * [VneshneeInbox].
 */
object VneshneeTaste {

    enum class Signal(val delta: Double) {
        OPENED(0.05),
        QUOTED(0.12),
        KEPT(0.20),
        IGNORED(-0.04),
    }

    const val THRESHOLD = 0.5
    const val DEFAULT_WEIGHT = 0.5

    /** Ключевые слова для отнесения заголовка к теме (v0, без эмбеддингов). */
    private val KEYWORDS: Map<String, List<String>> = mapOf(
        "космос" to listOf("космос", "астроном", "звёзд", "планет", "телескоп", "галактик"),
        "археология" to listOf("археолог", "раскоп", "древн", "ископаем", "курган"),
        "лингвистика" to listOf("лингвист", "язык", "слово", "граммат", "диалект"),
        "философия" to listOf("философ", "этик", "быти", "смысл"),
        "математика" to listOf("математ", "теорем", "алгебр", "геометр", "числ"),
        "биология" to listOf("биолог", "эволюц", "геном", "клетк", "вид"),
        "климат" to listOf("климат", "погод", "потеплен", "ледник", "атмосфер"),
        "города" to listOf("город", "архитектур", "урбан", "улиц", "здани"),
        "искусство" to listOf("искусств", "музей", "выставк", "картин", "живопис"),
        "мозг" to listOf("мозг", "нейро", "психолог", "памят", "сознани"),
        "технологии" to listOf("технолог", "нейросет", "робот", "алгоритм", "искусственный интеллект"),
        "лонгриды" to listOf("лонгрид", "эссе", "очерк", "репортаж"),
    )

    fun defaultWeights(): Map<String, Double> = KEYWORDS.keys.associateWith { DEFAULT_WEIGHT }

    /** Новый вес темы после сигнала поведения; 0..1, тема появляется при первой встрече. */
    fun apply(
        weights: Map<String, Double>,
        topic: String,
        signal: Signal,
    ): Map<String, Double> {
        val t = topic.trim().lowercase(Locale.ROOT)
        if (t.isEmpty()) return weights
        val cur = weights[t] ?: DEFAULT_WEIGHT
        val next = (cur + signal.delta).coerceIn(0.0, 1.0)
        return weights + (t to round3(next))
    }

    fun score(weights: Map<String, Double>, topic: String?): Double {
        val t = topic?.trim()?.lowercase(Locale.ROOT) ?: return DEFAULT_WEIGHT
        return weights[t] ?: DEFAULT_WEIGHT
    }

    /**
     * Строго выше порога: нейтральный вес 0.5 и неопознанная тема идут в архив,
     * иначе «входящими» было бы всё подряд (тест это сразу поймал).
     */
    fun isInteresting(weights: Map<String, Double>, topic: String?): Boolean {
        if (topic == null) return false
        return score(weights, topic) > THRESHOLD
    }

    /** Тема заголовка по ключевым словам; null — ничего не опознано. */
    fun topicFor(title: String): String? {
        val s = title.lowercase(Locale.ROOT)
        return KEYWORDS.entries.firstOrNull { (_, words) -> words.any { s.contains(it) } }?.key
    }

    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0
}
