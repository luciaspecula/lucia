package com.openminis.app.agent.potok

import java.util.Locale

/**
 * [E-dream-collective] Коллективное бессознательное — библиотека форм:
 * 12 архетипов Юнга (`arhetipy-yunga.md`) и 20 мотивов Проппа (`motivy-proppa.md`).
 *
 * Формат строки: `id | имя | описание | теги | образ`
 *   A01 | Персона (Маска) | ... | стыд, вина, роль, фасад | «голова держится прямо»
 *
 * Главное правило (архитектура §4, §9): форма попадает в сон **только** если
 * связана с личным остатком — связь по тегам, порог 0.55; иначе сон остаётся
 * без коллективного (это важнее, чем «чтоб был»).
 *
 * Как считается связь (v0, детерминированно, без эмбеддингов):
 *   - 0.6 — аффект-тег остатка совпал с одним из тегов формы;
 *   - +0.2 за каждый тег формы (от 4 букв), чей корень (первые 4 буквы) есть в
 *     тексте остатка (тема), максимум +0.4.
 * Отсюда порог 0.55 = «совпал аффект-тег» (0.6) или «две темы без тега».
 */
object PotokCollective {

    const val DIR = "/var/minis/shared/lyusya/potok/collective"
    const val ARCHETYPES_FILE = "arhetipy-yunga.md"
    const val MOTIVES_FILE = "motivy-proppa.md"
    const val THRESHOLD = 0.55

    const val TAG_MATCH = 0.6
    const val THEME_STEP = 0.2
    const val THEME_CAP = 0.4
    const val THEME_MIN_LEN = 4

    val ARCHETYPE = "архетип"
    val MOTIVE = "мотив"

    data class Item(
        val id: String,
        val name: String,
        val description: String,
        val tags: List<String>,
        val image: String,
        val kind: String,
    )

    private val ID_RE = Regex("""^[AP]\d{2}$""")

    /** «A01 | ... | теги | образ» → карточки; заголовки и мусор пропускаются. */
    fun parse(text: String, kind: String): List<Item> = text.lineSequence().mapNotNull { raw ->
        val s = raw.trim()
        if (s.isEmpty() || s.startsWith("#")) return@mapNotNull null
        val p = s.split("|").map { it.trim() }
        if (p.size < 5 || !ID_RE.matches(p[0])) return@mapNotNull null
        val tags = p[3].split(",").map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }
        Item(
            id = p[0],
            name = p[1],
            description = p[2],
            tags = tags,
            image = p[4].trim('«', '»', '"'),
            kind = kind,
        )
    }.toList()

    /**
     * Мера связи остатка с формой (0..1): совпадение аффект-тега (+0.6) и
     * «тема» — корень тега формы в тексте остатка (+0.2, не больше +0.4).
     */
    fun linkScore(tag: String, text: String, item: Item): Double {
        val t = tag.trim().lowercase(Locale.US)
        var score = 0.0
        if (t.isNotEmpty() && item.tags.any { it == t }) score += TAG_MATCH
        val low = text.lowercase(Locale.US)
        val hits = item.tags.count { it != t && it.length >= THEME_MIN_LEN && low.contains(it.take(THEME_MIN_LEN)) }
        score += kotlin.math.min(THEME_CAP, THEME_STEP * hits)
        return score.coerceIn(0.0, 1.0)
    }

    /** Лучшая форма для остатка; null — если максимум ниже порога (сон без коллективного). */
    fun best(
        residual: PotokUnconscious.Residual,
        items: List<Item>,
        threshold: Double = THRESHOLD,
    ): Pair<Item, Double>? {
        var best: Item? = null
        var bestScore = 0.0
        for (it in items) {
            val s = linkScore(residual.tag, residual.text, it)
            if (s > bestScore) {
                bestScore = s
                best = it
            }
        }
        return if (best != null && bestScore >= threshold) best to bestScore else null
    }
}
