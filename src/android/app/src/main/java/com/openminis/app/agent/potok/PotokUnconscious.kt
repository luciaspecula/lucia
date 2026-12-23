package com.openminis.app.agent.potok

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/**
 * [E-dream-unconscious] Личное бессознательное — «остатки дня» и пул с весами.
 *
 * Источник — markdown-файлы `potok/unconscious/YYYY-MM-DD.md`:
 *   `дата | тип | текст | тег | valence | вес | статус`
 * Пулом (веса, статусы, лестница повторений) управляет `pool.json` рядом.
 *
 * Здесь чистая логика без Android и файлов: разбор строки/пула, забывание
 * (×0.85/день, < 0.05 → faded), pin (вес не падает), реафирмация после сна,
 * интервалы 1→3→7→14→30, тема-тренер (тег ≥3 остатка за неделю), возврат по
 * триггеру (+0.5 к забытому с тем же тегом), порог важности 0.6 → авто-pin,
 * и выбор 1–3 остатков в сон (∝ вес × |valence|, по возможности разных по тегу).
 *
 * Всё согласовано с `potok/sny-s-bessoznatelnym-arhitektura.md` §9–11 (23.12).
 */
object PotokUnconscious {

    const val DIR = "/var/minis/shared/lyusya/potok/unconscious"
    const val POOL_FILE = "pool.json"

    /** pin не больше 7 одновременно (архитектура: pin ≤ 5–7). */
    const val MAX_PINS = 7
    /** Порог важности: importance ≥ 0.6 → авто-pin. */
    const val PIN_THRESHOLD = 0.6
    /** Забывание: вес ×0.85 за день без касания. */
    const val DECAY_PER_DAY = 0.85
    /** Ниже этого веса остаток «забыт» (faded) — не удаляется, но сам не всплывает. */
    const val MIN_WEIGHT = 0.05
    /** Реафирмация после сна: вес +0.5 (до 1). */
    const val REAFFIRM_BOOST = 0.5
    /** Возврат по триггеру: новый остаток того же тега воскрешает забытое (+0.5). */
    const val TRIGGER_BOOST = 0.5
    /** Тема-тренер: тег, собравший ≥3 остатка за окно в 7 дней. */
    const val THEME_MIN_COUNT = 3
    const val THEME_WINDOW_DAYS = 7
    /** Тема-тренер поднимает шанс своих остатков в выборе на сон. */
    const val THEME_SELECT_MULT = 1.5

    /** Лестница интервалов повторения (дни): каждое новое всплывание → следующая ступень. */
    val INTERVALS_DAYS = listOf(1, 3, 7, 14, 30)

    const val ACTIVE = "active"
    const val PINNED = "pinned"
    const val FADED = "faded"
    val TYPES = setOf("unspoken", "rejected", "unfinished", "unnoticed")

    private val DATE_RE = Regex("""\d{4}-\d{2}-\d{2}""")

    /** Один остаток дня. */
    data class Residual(
        val id: String,
        val date: String,
        val type: String,
        val text: String,
        val tag: String,
        val valence: Double,
        var weight: Double,
        var status: String = ACTIVE,
        /** Дата, на которую вес актуален (последнее касание/реафирмация). */
        var touched: String = date,
        /** Сколько раз всплывал в снах. */
        var dreams: Int = 0,
        /** Дата следующего повторения (лестница), null — ещё не снился. */
        var due: String? = null,
    )

    /** Пул: все остатки, когда-либо попавшие в бессознательное. */
    data class Pool(
        var updated: String = "",
        val items: MutableList<Residual> = mutableListOf(),
    )

    // ---- Даты ---------------------------------------------------------------

    private fun fmt(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }

    fun addDays(day: String, n: Int): String = runCatching {
        fmt().format(fmt().parse(day)!!.time + n * 86_400_000L)
    }.getOrDefault(day)

    fun daysBetween(from: String, to: String): Int = runCatching {
        ((fmt().parse(to)!!.time - fmt().parse(from)!!.time) / 86_400_000L).toInt()
    }.getOrDefault(0)

    // ---- Разбор -------------------------------------------------------------

    /**
     * Строки дневного файла → остатки. Формат:
     * `дата | тип | текст | тег | valence | вес | статус`; `|` внутри текста допустим.
     * Мусорные строки и заголовки пропускаются молча.
     */
    fun parseDay(text: String, day: String): List<Residual> {
        val out = mutableListOf<Residual>()
        var n = 0
        for (raw in text.lineSequence()) {
            val s = raw.trim()
            if (s.isEmpty() || s.startsWith("#")) continue
            val p = s.split("|").map { it.trim() }
            if (p.size < 7) continue
            val date = p[0]
            if (!DATE_RE.matches(date)) continue
            val type = p[1].lowercase(Locale.US)
            if (type !in TYPES) continue
            val tail = p.subList(p.size - 4, p.size)
            val body = p.subList(2, p.size - 4).joinToString(" | ")
            if (body.isEmpty()) continue
            val tag = tail[0].lowercase(Locale.US)
            val valence = tail[1].replace("+", "").toDoubleOrNull()?.coerceIn(-1.0, 1.0) ?: continue
            val weight = tail[2].toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: continue
            val status = tail[3].lowercase(Locale.US).let { if (it == PINNED || it == FADED) it else ACTIVE }
            n++
            out.add(
                Residual(
                    id = "$day#$n",
                    date = date,
                    type = type,
                    text = body,
                    tag = tag,
                    valence = valence,
                    weight = weight,
                    status = status,
                    touched = date,
                ),
            )
        }
        return out
    }

    fun parsePool(json: String?): Pool {
        if (json.isNullOrBlank()) return Pool()
        return runCatching {
            val o = JSONObject(json)
            val pool = Pool(o.optString("updated", ""))
            val arr = o.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val id = it.optString("id", "")
                if (id.isEmpty()) continue
                pool.items.add(
                    Residual(
                        id = id,
                        date = it.optString("date", ""),
                        type = it.optString("type", "unspoken"),
                        text = it.optString("text", ""),
                        tag = it.optString("tag", ""),
                        valence = it.optDouble("valence", 0.0),
                        weight = it.optDouble("weight", 0.0),
                        status = it.optString("status", ACTIVE),
                        touched = it.optString("touched", it.optString("date", "")),
                        dreams = it.optInt("dreams", 0),
                        due = it.optString("due", "").takeIf { d -> d.isNotEmpty() && d != "null" },
                    ),
                )
            }
            pool
        }.getOrDefault(Pool())
    }

    fun poolJson(pool: Pool): String {
        val arr = JSONArray()
        for (r in pool.items) {
            val o = JSONObject()
                .put("id", r.id)
                .put("date", r.date)
                .put("type", r.type)
                .put("text", r.text)
                .put("tag", r.tag)
                .put("valence", r.valence)
                .put("weight", r.weight)
                .put("status", r.status)
                .put("touched", r.touched)
                .put("dreams", r.dreams)
            if (r.due != null) o.put("due", r.due)
            arr.put(o)
        }
        return JSONObject().put("updated", pool.updated).put("items", arr).toString()
    }

    // ---- Пул: пополнение, забывание, тренер ---------------------------------

    /**
     * Добавляет в пул новые остатки из дневных файлов (по порядку дат).
     * Новый остаток того же тега воскрешает забытое (faded) старшее: +0.5 к весу.
     * Возвращает число добавленных.
     */
    fun ingest(pool: Pool, days: Map<String, String>, today: String): Int {
        var added = 0
        val known = pool.items.map { it.id }.toMutableSet()
        for ((day, text) in days.toSortedMap()) {
            for (r in parseDay(text, day)) {
                if (!known.add(r.id)) continue
                pool.items.add(r)
                added++
                for (old in pool.items) {
                    if (old.id == r.id || old.status != FADED) continue
                    if (old.tag == r.tag) {
                        old.weight = (old.weight + TRIGGER_BOOST).coerceAtMost(1.0)
                        old.status = ACTIVE
                        old.touched = today
                    }
                }
            }
        }
        return added
    }

    /** Забывание: вес ×0.85 за каждый день без касания; < 0.05 → faded. Pin не тает. */
    fun decay(pool: Pool, today: String) {
        for (r in pool.items) {
            if (r.status == FADED) continue
            if (r.status == PINNED) {
                // [E-dream-trainer] pin — «не забывать»: вес не падает.
                r.touched = today
                continue
            }
            val d = daysBetween(r.touched, today)
            if (d <= 0) continue
            var w = r.weight
            repeat(d) { w *= DECAY_PER_DAY }
            r.weight = w
            r.touched = today
            if (w < MIN_WEIGHT) r.status = FADED
        }
        pool.updated = today
    }

    /** Теги за окно [today-6 .. today]: тег → сколько остатков. */
    fun themeCounts(pool: Pool, today: String): Map<String, Int> {
        val res = mutableMapOf<String, Int>()
        for (r in pool.items) {
            if (r.date > today) continue
            val age = daysBetween(r.date, today)
            if (age in 0 until THEME_WINDOW_DAYS) res[r.tag] = (res[r.tag] ?: 0) + 1
        }
        return res
    }

    fun isThemeTrainer(tag: String, themes: Map<String, Int>): Boolean =
        (themes[tag] ?: 0) >= THEME_MIN_COUNT

    /**
     * Важность остатка 0..1: |valence| + тема-тренер +0.20 + уже снился +0.15
     * + недоделанное +0.15 + pin +0.10.
     */
    fun importance(r: Residual, themes: Map<String, Int>): Double {
        var s = abs(r.valence).coerceIn(0.0, 1.0)
        if (isThemeTrainer(r.tag, themes)) s += 0.20
        if (r.dreams > 0) s += 0.15
        if (r.type == "unfinished") s += 0.15
        if (r.status == PINNED) s += 0.10
        return s.coerceAtMost(1.0)
    }

    /** Авто-pin: важность ≥ 0.6 → pinned, но всего pinned не больше [MAX_PINS]. */
    fun autoPin(pool: Pool, today: String): Int {
        val themes = themeCounts(pool, today)
        var pins = pool.items.count { it.status == PINNED }
        var changed = 0
        for (r in pool.items) {
            if (r.status != ACTIVE) continue
            if (importance(r, themes) < PIN_THRESHOLD) continue
            if (pins >= MAX_PINS) break
            r.status = PINNED
            pins++
            changed++
        }
        return changed
    }

    /** Ручной pin: true — если поставлен (или уже стоял); false — лимит pin исчерпан. */
    fun pin(pool: Pool, id: String): Boolean {
        val r = pool.items.firstOrNull { it.id == id } ?: return false
        if (r.status == PINNED) return true
        if (pool.items.count { it.status == PINNED } >= MAX_PINS) return false
        r.status = PINNED
        return true
    }

    // ---- Выбор в сон и реафирмация ------------------------------------------

    private fun choiceWeight(r: Residual, themes: Map<String, Int>): Double {
        val base = r.weight * abs(r.valence).coerceAtLeast(0.05)
        return if (isThemeTrainer(r.tag, themes)) base * THEME_SELECT_MULT else base
    }

    /**
     * 1–[max] остатков в сон: вероятность ∝ вес × |valence| (тема-тренер ×1.5),
     * по возможности разных по тегу (сначала добираем свежие теги).
     */
    fun select(
        pool: Pool,
        today: String,
        rnd: Random = Random.Default,
        max: Int = 3,
    ): List<Residual> {
        val themes = themeCounts(pool, today)
        val cand = pool.items.filter { it.status != FADED && it.weight > 0.0 }.toMutableList()
        if (cand.isEmpty()) return emptyList()
        val want = max.coerceAtLeast(1).coerceAtMost(cand.size)
        val chosen = mutableListOf<Residual>()
        val usedTags = mutableSetOf<String>()
        while (chosen.size < want && cand.isNotEmpty()) {
            val fresh = cand.filter { it.tag !in usedTags }
            val now = if (fresh.isNotEmpty()) fresh else cand
            val weights = now.map { choiceWeight(it, themes) }
            val total = weights.sum()
            if (total <= 0.0) break
            var roll = rnd.nextDouble() * total
            var idx = 0
            while (idx < now.size - 1 && roll > weights[idx]) {
                roll -= weights[idx]
                idx++
            }
            val pick = now[idx]
            chosen.add(pick)
            cand.remove(pick)
            usedTags.add(pick.tag)
        }
        return chosen
    }

    /** Следующая ступень лестницы для остатка (по числу всплываний). */
    fun nextInterval(r: Residual): Int =
        INTERVALS_DAYS[(r.dreams - 1).coerceIn(0, INTERVALS_DAYS.size - 1)]

    /** После сна: вес +0.5 (до 1), ступень лестницы вперёд, due = today + интервал. */
    fun reaffirm(r: Residual, today: String) {
        r.weight = (r.weight + REAFFIRM_BOOST).coerceAtMost(1.0)
        r.dreams += 1
        r.due = addDays(today, nextInterval(r))
        r.touched = today
        if (r.status == FADED) r.status = ACTIVE
    }

    /** Короткая подпись остатка для dream-tech: только id и числа, без текста. */
    fun techLine(id: String, weightBefore: Double, weightAfter: Double, nextDays: Int): String =
        "остаток $id вес %.2f→%.2f след. %dд".format(Locale.US, weightBefore, weightAfter, nextDays)
}
