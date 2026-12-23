package com.openminis.app.agent.potok

import com.openminis.app.agent.potok.PotokHeart.Channel
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * [T-potok-dream] Чистая логика «Поток → сны»: конфиг без пересборки,
 * разбор журнала за день, блок промпта и обратное влияние сна на влечения.
 *
 * Здесь нет Android и файловых путей — только строки и числа, чтобы всё
 * проверялось JVM-тестами. Чтение файлов и вызов модели живут в [DreamPass].
 *
 * Конфиг: `/var/minis/shared/lyusya/potok/dream-config.json` (любое поле можно
 * опустить — берётся дефолт; `enabled:false` выключает всё влияние).
 * Дефолт: сон мягко гасит социальное и незавершённое, чуть поднимает
 * любопытство — «после сна тянет узнать, а не писать».
 */
object PotokDream {

    const val CONFIG_PATH = "/var/minis/shared/lyusya/potok/dream-config.json"
    const val JOURNAL_DIR = "/var/minis/shared/lyusya/potok"

    /** Порядок каналов как в конфиге/примерах (social, curiosity, unfinished, anxiety). */
    val FEEDBACK_CHANNELS: List<Pair<String, Channel>> = listOf(
        "social" to Channel.SOCIAL,
        "curiosity" to Channel.CURIOSITY,
        "unfinished" to Channel.UNFINISHED,
        "anxiety" to Channel.ANXIETY,
    )

    /** Порядок строки «настроение» — как в согласованном примере промпта. */
    val MOOD_CHANNELS: List<Pair<String, Channel>> = listOf(
        "curiosity" to Channel.CURIOSITY,
        "anxiety" to Channel.ANXIETY,
        "social" to Channel.SOCIAL,
        "unfinished" to Channel.UNFINISHED,
    )

    val DEFAULT_FEEDBACK: Map<String, Double> = linkedMapOf(
        "social" to -0.06,
        "curiosity" to 0.05,
        "unfinished" to -0.03,
        "anxiety" to 0.0,
    )

    /** [E-dream-unconscious] настройки личного бессознательного (остатки). */
    data class UnconsciousCfg(
        val enabled: Boolean = true,
        val dir: String = PotokUnconscious.DIR,
        /** Сколько остатков берём в сон: [min, max]. */
        val pull: List<Int> = listOf(1, 3),
        val decayPerDay: Double = PotokUnconscious.DECAY_PER_DAY,
        val minWeight: Double = PotokUnconscious.MIN_WEIGHT,
    )

    /** [E-dream-collective] настройки коллективного слоя (архетипы/мотивы). */
    data class CollectiveCfg(
        val enabled: Boolean = true,
        val dir: String = PotokCollective.DIR,
        val maxPull: Int = 1,
        val linkThreshold: Double = PotokCollective.THRESHOLD,
    )

    data class Config(
        val enabled: Boolean = true,
        val promptBlock: Boolean = true,
        val peak: Boolean = true,
        val unspoken: Boolean = true,
        val feedbackEnabled: Boolean = true,
        val feedback: Map<String, Double> = DEFAULT_FEEDBACK,
        val maxFeedback: Double = 0.15,
        val sourceMasking: Boolean = true,
        val unconscious: UnconsciousCfg = UnconsciousCfg(),
        val collective: CollectiveCfg = CollectiveCfg(),
    )

    /** Строка журнала Потока (см. [PotokJournal.Entry]). */
    data class JournalLine(
        val tsSec: Long,
        val p: Double?,
        val source: String,
        val limit: String,
        val action: String,
        val out: String,
    )

    data class Peak(val channel: Channel?, val value: Double)

    data class Unspoken(val time: String, val channel: Channel?, val limiter: String)

    // ---- Конфиг ---------------------------------------------------------------

    /** JSON → [Config]; пусто/битое/отсутствующее поле → дефолт. Никогда не бросает. */
    fun parseConfig(json: String?): Config {
        val def = Config()
        if (json.isNullOrBlank()) return def
        return runCatching {
            val o = JSONObject(json)
            val fb = def.feedback.toMutableMap()
            val fo = o.optJSONObject("feedback")
            if (fo != null) {
                for ((key, _) in def.feedback) {
                    if (fo.has(key) && !fo.isNull(key)) {
                        val v = fo.optDouble(key, def.feedback[key] ?: 0.0)
                        if (!v.isNaN()) fb[key] = v
                    }
                }
            }
            val un = o.optJSONObject("unconscious")
            val unCfg = def.unconscious.let { d ->
                if (un == null) d else d.copy(
                    enabled = un.optBoolean("enabled", d.enabled),
                    dir = un.optString("dir", d.dir).ifBlank { d.dir },
                    pull = intList(un.optJSONArray("pull"), d.pull),
                    decayPerDay = un.optDouble("decayPerDay", d.decayPerDay)
                        .let { if (it.isNaN()) d.decayPerDay else it },
                    minWeight = un.optDouble("minWeight", d.minWeight)
                        .let { if (it.isNaN()) d.minWeight else it },
                )
            }
            val co = o.optJSONObject("collective")
            val coCfg = def.collective.let { d ->
                if (co == null) d else d.copy(
                    enabled = co.optBoolean("enabled", d.enabled),
                    dir = co.optString("dir", d.dir).ifBlank { d.dir },
                    maxPull = co.optInt("maxPull", d.maxPull),
                    linkThreshold = co.optDouble("linkThreshold", d.linkThreshold)
                        .let { if (it.isNaN()) d.linkThreshold else it },
                )
            }
            def.copy(
                enabled = o.optBoolean("enabled", def.enabled),
                promptBlock = o.optBoolean("promptBlock", def.promptBlock),
                peak = o.optBoolean("peak", def.peak),
                unspoken = o.optBoolean("unspoken", def.unspoken),
                feedbackEnabled = o.optBoolean("feedbackEnabled", def.feedbackEnabled),
                feedback = fb,
                maxFeedback = o.optDouble("maxFeedback", def.maxFeedback).let {
                    if (it.isNaN()) def.maxFeedback else kotlin.math.abs(it)
                },
                sourceMasking = o.optBoolean("sourceMasking", def.sourceMasking),
                unconscious = unCfg,
                collective = coCfg,
            )
        }.getOrDefault(def)
    }

    /** [1,3] из JSON-массива; мусор/пусто → дефолт; min ≤ max, не меньше 1. */
    private fun intList(arr: JSONArray?, def: List<Int>): List<Int> {
        if (arr == null || arr.length() == 0) return def
        val nums = (0 until arr.length()).mapNotNull { i ->
            val v = arr.optInt(i, -1)
            if (v >= 0) v else null
        }
        if (nums.isEmpty()) return def
        val lo = nums.first().coerceAtLeast(1)
        val hi = nums.getOrElse(1) { lo }.coerceAtLeast(lo)
        return listOf(lo, hi)
    }

    // ---- Журнал ---------------------------------------------------------------

    /** JSONL за день → строки; битые строки пропускаются молча. */
    fun parseJournal(text: String): List<JournalLine> = text.lineSequence()
        .mapNotNull { raw ->
            val s = raw.trim()
            if (s.isEmpty()) return@mapNotNull null
            runCatching {
                val o = JSONObject(s)
                val p = if (!o.has("p") || o.isNull("p")) null else o.optDouble("p").takeIf { !it.isNaN() }
                JournalLine(
                    tsSec = o.optLong("ts", 0L),
                    p = p,
                    source = o.optString("src", "rules"),
                    limit = o.optString("limit", "none"),
                    action = o.optString("action", "nothing"),
                    out = o.optString("out", "-"),
                )
            }.getOrNull()
        }
        .toList()

    /** Канал из поля `out` («curiosity:intrigue», «queued:social:calm»); иначе null. */
    fun channelOf(out: String?): Channel? {
        if (out.isNullOrBlank() || out == "-") return null
        val tokens = out.lowercase(Locale.US).split(Regex("[^a-z]+"))
        return Channel.entries.firstOrNull { it.name.lowercase(Locale.US) in tokens }
    }

    /** Пик дня: максимальное p; канал — из этой строки, иначе из самой «громкой» с каналом. */
    fun peakOfDay(lines: List<JournalLine>): Peak? {
        val withP = lines.filter { it.p != null }
        val top = withP.maxByOrNull { it.p ?: 0.0 } ?: return null
        val ch = channelOf(top.out)
            ?: withP.filter { channelOf(it.out) != null }.maxByOrNull { it.p ?: 0.0 }?.let { channelOf(it.out) }
        return Peak(ch, top.p ?: 0.0)
    }

    /**
     * «Несказанное»: решения с действием nothing, погашенные ограничителем
     * (quiet_hours/no_repeat/unanswered/budget/duplicate), первые [max] по времени.
     * «disabled» (Поток выключен) — не несказанное, а выключенный Поток.
     */
    fun unspokenOfDay(
        lines: List<JournalLine>,
        timeZone: TimeZone = TimeZone.getDefault(),
        max: Int = 3,
    ): List<Unspoken> {
        val fmt = SimpleDateFormat("HH:mm", Locale.US).apply { this.timeZone = timeZone }
        return lines.asSequence()
            .filter { it.action == "nothing" && it.limit.isNotBlank() && it.limit != PotokLimiters.NONE && it.limit != "disabled" }
            .sortedBy { it.tsSec }
            .take(max)
            .map { Unspoken(fmt.format(Date(it.tsSec * 1000L)), channelOf(it.out), it.limit) }
            .toList()
    }

    // ---- Блок промпта ---------------------------------------------------------

    /**
     * «=== Поток перед сном ===»: настроение, доминанта дня и несказанное.
     * [fallbackChannel] подставляется в доминанту, если журнал не назвал канал.
     */
    fun promptBlock(
        drives: Map<Channel, Double>,
        fatigue: Double,
        peak: Peak?,
        peakEnabled: Boolean,
        unspoken: List<Unspoken>,
        unspokenEnabled: Boolean,
        fallbackChannel: Channel? = null,
    ): String = buildString {
        append("=== Поток перед сном ===\n")
        append("настроение: ")
        append(MOOD_CHANNELS.joinToString(" ") { (key, ch) ->
            "%s=%.2f".format(Locale.US, key, drives[ch] ?: 0.0)
        })
        append(" fatigue=%.2f".format(Locale.US, fatigue))
        if (peakEnabled && peak != null) {
            val ch = peak.channel ?: fallbackChannel
            append("\nдоминанта дня: ")
            if (ch != null) append(ch.name).append(' ')
            append("(пик %.2f)".format(Locale.US, peak.value))
        }
        if (unspokenEnabled && unspoken.isNotEmpty()) {
            append("\nнесказанное: ")
            append(unspoken.joinToString("; ") { u ->
                val ch = u.channel
                if (ch != null) "${u.time} ${ch.name} (погашено: ${u.limiter})"
                else "${u.time} (погашено: ${u.limiter})"
            })
        }
    }

    /** Одна строка-фон, которая идёт в промпт вместе с блоком. */
    const val PROMPT_BACKGROUND_LINE =
        "Фон этой ночи — то, что накопилось у меня за день; пусть это чувствуется в образе, " +
            "но слов «Поток», «драйв», «curiosity» и чисел в тексте сна не произноси."

    // ---- Обратное влияние -----------------------------------------------------

    /** Дельты сна к влечениям: по модулю ≤ maxFeedback, нули пропущены. */
    fun feedbackDeltas(cfg: Config): List<Pair<Channel, Double>> {
        if (!cfg.enabled || !cfg.feedbackEnabled) return emptyList()
        val cap = kotlin.math.abs(cfg.maxFeedback)
        if (cap <= 0.0) return emptyList()
        return FEEDBACK_CHANNELS.mapNotNull { (key, ch) ->
            val raw = cfg.feedback[key] ?: 0.0
            if (raw.isNaN() || raw == 0.0) return@mapNotNull null
            val d = raw.coerceIn(-cap, cap)
            if (d == 0.0) null else ch to d
        }
    }

    fun keyOf(channel: Channel): String =
        FEEDBACK_CHANNELS.firstOrNull { it.second == channel }?.first ?: channel.name.lowercase(Locale.US)

    /** «social-0.06 curiosity+0.05» — знак всегда, два знака после точки. */
    fun feedbackText(deltas: List<Pair<Channel, Double>>): String =
        deltas.joinToString(" ") { (ch, d) ->
            "%s%+.2f".format(Locale.US, keyOf(ch), d)
        }
}
