package com.openminis.app.agent.potok

import android.content.Context
import org.json.JSONObject
import kotlin.math.exp

/**
 * Lucia: Поток, but inside the app instead of beside it.
 *
 * Until now the drives lived in a Python daemon in the Linux sandbox and reached
 * the chat through a bridge: a process that could die, a file that could go
 * stale, and a cron task that could fire with a timestamp from three days ago.
 * The model itself is tiny — five numbers, an exponential approach to a target,
 * and a Schmitt trigger — so it belongs in the same process that shows the
 * notification.
 *
 * What stays outside: dreams. Those need a language model and a memory pass;
 * this class only carries the **state** (what she wants and how strongly) and the
 * **decision** (speak now or not).
 *
 * The numbers are the ones tuned in the Python core, kept identical on purpose:
 * two implementations that disagree make every observation about behaviour
 * meaningless.
 */
class PotokHeart(private val context: Context) {

    enum class Channel { CURIOSITY, ANXIETY, SOCIAL, UNFINISHED }

    /** Trigger (fire), release (arm again), weight (how loud it outranks others). */
    private data class Rule(val trip: Double, val release: Double, val weight: Double)

    /**
     * [E-hvosty-potoka] Пороги (trip/release) — теперь данные из [PotokPrefs.Config],
     * а не константы в коде: «поднять дефолты» = настройка, не пересборка.
     * Веса (weight) остаются в коде.
     */
    private fun rules(): Map<Channel, Rule> {
        val c = PotokPrefs.get(context)
        return mapOf(
            Channel.CURIOSITY to Rule(c.tripCuriosity, c.releaseCuriosity, 1.45),
            // Curiosity outranks social on purpose: the owner asked that the world
            // should not always lose to him (05.12).
            Channel.ANXIETY to Rule(c.tripAnxiety, c.releaseAnxiety, 1.15),
            Channel.SOCIAL to Rule(c.tripSocial, c.releaseSocial, 1.00),
            // [E-kalibrovka-22-12] Был 0.62 при базе 0.10 — канал не срабатывал
            // никогда. База 0.30, порог 0.25: после noteFinished (0.05) недоделанное
            // растёт ~6,4 ч (tau 4 ч) до порога и мягко напоминает; остывает до
            // release 0.20, перевзвод — после следующего noteFinished.
            Channel.UNFINISHED to Rule(c.tripUnfinished, c.releaseUnfinished, 1.20),
        )
    }

    private val fatigueVeto = 0.82

    /** [T-potok-screen-thresholds] Порог срабатывания — читается экраном настроек,
     *  чтобы под слайдером было видно, где «включится». Логику не меняет. */
    fun tripOf(channel: Channel): Double = rules()[channel]?.trip ?: 1.0

    /** Порог перевзвода канала (ниже него канал снова готов сработать). */
    fun releaseOf(channel: Channel): Double = rules()[channel]?.release ?: 0.0

    /** Уровень усталости, при котором канал не срабатывает вовсе. */
    val fatigueVetoLevel: Double get() = fatigueVeto

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var drives: MutableMap<Channel, Double> = mutableMapOf(
        Channel.CURIOSITY to 0.40,
        Channel.ANXIETY to 0.12,
        Channel.SOCIAL to 0.55,
        Channel.UNFINISHED to 0.10,
    )
    var fatigue: Double = 0.22
        private set

    /** [E-hvosty-potoka] Последняя энергия (0..1) от сервиса; по умолчанию 0.5. */
    var lastEnergy: Double = 0.5
        private set

    private val armed = mutableMapOf(
        Channel.CURIOSITY to true,
        Channel.ANXIETY to true,
        Channel.SOCIAL to true,
        Channel.UNFINISHED to true,
    )

    /** [T-lucia-potok-rearm] Highest value since the channel last fired. */
    private val peak = mutableMapOf<Channel, Double>()

    /** [E-kalibrovka-22-12] When the owner last spoke; 0 = ещё не было контакта. */
    private var lastContactAt: Long = 0L

    /** [T-lucia-potok-rearm] How far under the trip line a channel counts as released. */
    private val RE_ARM_GAP = 0.08

    /** [T-lucia-potok-rearm] Or a drop of this much from the peak that fired. */
    private val PEAK_DROP = 0.15
    private val history = ArrayDeque<Channel>()
    private var lastTickMs = 0L

    init {
        load()
        PotokPrefs.get(context) // warm the settings cache for the first tick
    }

    /**
     * Advances the model. Called by the service on a slow timer (a minute is
     * plenty: the time constants are hours, not seconds).
     */
    fun tick(nowMs: Long = System.currentTimeMillis(), energy: Double = lastEnergy, groggy: Boolean = false) {
        lastEnergy = energy.coerceIn(0.0, 1.0)
        if (lastTickMs == 0L) {
            lastTickMs = nowMs
            return
        }
        val dtHours = (nowMs - lastTickMs) / 3_600_000.0
        lastTickMs = nowMs
        if (dtHours <= 0) return

        val circ = circadian(nowMs)
        // [E-PotokSettings] Base levels and time constants come from the
        // "Поток" settings screen (prefs "lucia_potok", cached in PotokPrefs).
        // Every default equals the former hardcode, so an untouched setting
        // reproduces the old behaviour exactly.
        val cfg = PotokPrefs.get(context)
        val target = mapOf(
            Channel.CURIOSITY to (cfg.baseCuriosity + 0.34 * energy).coerceIn(0.0, 1.0),
            Channel.ANXIETY to (cfg.baseAnxiety + silenceRise(nowMs)).coerceIn(0.0, 1.0),
            Channel.SOCIAL to cfg.baseSocial,
            Channel.UNFINISHED to cfg.baseUnfinished,
        )
        // Slow here, fast in the Python core: hours, so a phone that slept all
        // night does not wake up at the top of every drive at once.
        val tauHours = mapOf(
            Channel.CURIOSITY to cfg.tauCuriosity,
            Channel.ANXIETY to cfg.tauAnxiety,
            Channel.SOCIAL to cfg.tauSocial,
            Channel.UNFINISHED to cfg.tauUnfinished,
        )
        for ((channel, tgt) in target) {
            val current = drives[channel] ?: 0.0
            val alpha = 1 - exp(-dtHours / (tauHours[channel] ?: 3.0))
            drives[channel] = (current + (tgt - current) * alpha).coerceIn(0.0, 1.0)
        }
        val fatigueTarget = (cfg.baseFatigue + 0.42 * circ + 0.08 * (1 - energy) + if (groggy) 0.14 else 0.0)
            .coerceIn(0.0, 1.0)
        // tau 0 (the default) = instant, as before the setting existed.
        fatigue = if (cfg.tauFatigue > 0.0) {
            val alpha = 1 - exp(-dtHours / cfg.tauFatigue)
            (fatigue + (fatigueTarget - fatigue) * alpha).coerceIn(0.0, 1.0)
        } else fatigueTarget

        saveThrottled()
    }

    /** What the owner did — resets the social clock, as a real conversation would. */
    fun noteContact(nowMs: Long = System.currentTimeMillis()) {
        drives[Channel.SOCIAL] = 0.0
        armed[Channel.SOCIAL] = false // must fall below release first
        lastContactAt = nowMs
        save()
    }

    /**
     * [E-kalibrovka-22-12] Тревога была постоянной (0.12 при пороге 0.60) и не
     * срабатывала никогда. Теперь она растёт с тишиной: после [ANXIETY_SILENCE_START_H]
     * часов без контакта (noteContact) добавка линейно идёт к +0.5, и к ~24 ч
     * цель 0.62 переходит порог 0.60. Контакт сбрасывает часы — тревога остывает
     * сама (tauAnxiety 1.5 ч) и канал снова взводится под порогом.
     */
    private fun silenceRise(nowMs: Long): Double {
        if (lastContactAt <= 0L) return 0.0
        val hours = (nowMs - lastContactAt) / 3_600_000.0
        if (hours <= ANXIETY_SILENCE_START_H) return 0.0
        val span = ANXIETY_SILENCE_FULL_H - ANXIETY_SILENCE_START_H
        return ANXIETY_SILENCE_GAIN * ((hours - ANXIETY_SILENCE_START_H) / span).coerceIn(0.0, 1.0)
    }

    /** [T-potok-dream] Обратное влияние сна: сдвиг влечения на delta (clamp 0..1) + save().
     *  armed не трогаем — Шмитт-триггер сам решит, готов ли канал сработать. */
    fun nudge(channel: Channel, delta: Double) {
        if (delta.isNaN() || delta == 0.0) return
        drives[channel] = ((drives[channel] ?: 0.0) + delta).coerceIn(0.0, 1.0)
        save()
    }

    fun noteFinished() {
        drives[Channel.UNFINISHED] = (drives[Channel.UNFINISHED] ?: 0.0).coerceAtMost(0.05)
        save()
    }

    fun noteCuriosity(delta: Double = 0.06) {
        drives[Channel.CURIOSITY] = ((drives[Channel.CURIOSITY] ?: 0.0) + delta).coerceIn(0.0, 1.0)
        save()
    }

    /**
     * Should she speak first? Returns the winning channel, or null.
     *
     * Arms and disarms exactly like the Python core: a drive fires once, then
     * waits until it falls under its release threshold, so one hot drive cannot
     * wake her every tick.
     */
    fun arbitrate(): Channel? {
        if (fatigue >= fatigueVeto) return null
        var best: Channel? = null
        var bestScore = 0.0
        for ((channel, rule) in rules()) {
            val value = drives[channel] ?: 0.0
            // [T-lucia-potok-rearm] Re-arm two ways, both gated by being under
            // the trip line (otherwise a channel that just fired would re-arm
            // on the very next tick and speak again):
            //  - below the effective release line — trip minus a small gap,
            //    never stricter than the absolute release;
            //  - or 0.15 below the peak that fired.
            // The old absolute-only line was below the channel's own
            // equilibrium (curiosity: release 0.44, equilibrium 0.53), so a
            // fired channel could never re-arm until the process restarted —
            // exactly one curious message per app launch.
            if (value > (peak[channel] ?: 0.0)) peak[channel] = value
            val releaseEff = maxOf(rule.release, rule.trip - RE_ARM_GAP)
            val dropped = value <= (peak[channel] ?: 1.0) - PEAK_DROP
            if (value < rule.trip && (value < releaseEff || dropped)) armed[channel] = true
            if (value < rule.trip || armed[channel] != true) continue
            var score = (value - rule.trip) * rule.weight
            // Variety: the same channel twice in a row yields to the others.
            if (history.lastOrNull() == channel) score *= 0.35
            if (score > bestScore) {
                bestScore = score
                best = channel
            }
        }
        if (best != null) {
            armed[best] = false
            peak[best] = drives[best] ?: 0.0
            history.addLast(best)
            while (history.size > 10) history.removeFirst()
            save()
        }
        return best
    }

    fun snapshot(): JSONObject {
        // Catch-up on read: the ticker is gated to active sessions, so while idle
        // the stored drives would freeze. Apply time-based decay up to now so the
        // UI / notification always show live values without extra wake-ups.
        tick(System.currentTimeMillis())
        return JSONObject().apply {
            put("curiosity", round(drives[Channel.CURIOSITY] ?: 0.0))
            put("anxiety", round(drives[Channel.ANXIETY] ?: 0.0))
            put("social", round(drives[Channel.SOCIAL] ?: 0.0))
            put("unfinished", round(drives[Channel.UNFINISHED] ?: 0.0))
            put("fatigue", round(fatigue))
        }
    }

    private fun round(v: Double) = Math.round(v * 100) / 100.0

    /** 0 in the afternoon, 1 around four in the morning, local time. */
    private fun circadian(nowMs: Long): Double {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY) + cal.get(java.util.Calendar.MINUTE) / 60.0
        return 0.5 + 0.5 * Math.sin(2 * Math.PI * (hour + 2) / 24)
    }

    /**
     * [D3-A P2-1] The service tick calls this every minute; drives move by
     * ~0.001 per tick (time constants are hours), so a per-tick SharedPreferences
     * write was almost always a no-op rewrite. Write when some stored value
     * visibly moved (> 0.01, the resolution the snapshot rounds to) or once
     * every 10 ticks, so `lastTickMs` and a slow drift still reach disk and an
     * idle tick stays cheap. The event paths (noteContact, noteFinished,
     * arbitrate) keep the unconditional save().
     */
    private fun saveThrottled() {
        ticksSinceSave++
        val moved = drives.entries.any { (k, v) -> kotlin.math.abs(v - (savedDrives[k] ?: -1.0)) > 0.01 } ||
            kotlin.math.abs(fatigue - savedFatigue) > 0.01
        if (!moved && ticksSinceSave < 10) return
        save()
    }

    /** Drives and fatigue as last written to prefs; empty / negative = never written. */
    private var savedDrives: Map<Channel, Double> = emptyMap()
    private var savedFatigue = -1.0
    private var ticksSinceSave = 0

    private fun save() {
        val obj = JSONObject()
            .put("curiosity", drives[Channel.CURIOSITY])
            .put("anxiety", drives[Channel.ANXIETY])
            .put("social", drives[Channel.SOCIAL])
            .put("unfinished", drives[Channel.UNFINISHED])
            .put("fatigue", fatigue)
            .put("lastTick", lastTickMs)
            .put("lastContact", lastContactAt)
        // [E-kalibrovka-23-12] armed/peak тоже на диск: раньше они жили только
        // в памяти процесса, и каждый перезапуск приложения заново взводил все
        // каналы — curiosity (почти всегда выше порога) стрелял сразу на старте.
        val armedObj = JSONObject()
        for (ch in Channel.entries) armedObj.put(ch.name, armed[ch] ?: true)
        val peakObj = JSONObject()
        for (ch in Channel.entries) peakObj.put(ch.name, peak[ch] ?: 0.0)
        obj.put("armed", armedObj).put("peak", peakObj)
        prefs.edit().putString("state", obj.toString()).apply()
        savedDrives = drives.toMap()
        savedFatigue = fatigue
        ticksSinceSave = 0
    }

    private fun load() {
        val raw = prefs.getString("state", null) ?: return
        runCatching {
            val o = JSONObject(raw)
            drives[Channel.CURIOSITY] = o.optDouble("curiosity", drives[Channel.CURIOSITY] ?: 0.4)
            drives[Channel.ANXIETY] = o.optDouble("anxiety", drives[Channel.ANXIETY] ?: 0.12)
            drives[Channel.SOCIAL] = o.optDouble("social", drives[Channel.SOCIAL] ?: 0.42)
            drives[Channel.UNFINISHED] = o.optDouble("unfinished", drives[Channel.UNFINISHED] ?: 0.1)
            fatigue = o.optDouble("fatigue", 0.22)
            lastTickMs = o.optLong("lastTick", 0L)
            lastContactAt = o.optLong("lastContact", 0L)
            o.optJSONObject("armed")?.let { a ->
                for (ch in Channel.entries) {
                    if (a.has(ch.name)) armed[ch] = a.optBoolean(ch.name, true)
                }
            }
            o.optJSONObject("peak")?.let { pk ->
                for (ch in Channel.entries) {
                    if (pk.has(ch.name)) peak[ch] = pk.optDouble(ch.name, 0.0)
                }
            }
        }
    }

    companion object {
        /** Prefs file shared by the model state, the settings and the initiative ritual. */
        const val PREFS = "lucia_potok"

        /** [E-kalibrovka-22-12] Часов тишины до начала роста тревоги. */
        const val ANXIETY_SILENCE_START_H = 6.0
        /** [E-kalibrovka-22-12] К этому времени добавка достигает максимума. */
        const val ANXIETY_SILENCE_FULL_H = 24.0
        /** [E-kalibrovka-22-12] Добавка к базе (0.12 + 0.50 = 0.62 > порога 0.60). */
        const val ANXIETY_SILENCE_GAIN = 0.50

        @Volatile
        private var instance: PotokHeart? = null

        fun get(context: Context): PotokHeart =
            instance ?: synchronized(this) {
                instance ?: PotokHeart(context.applicationContext).also { instance = it }
            }
    }
}

/**
 * [E-PotokSettings] The ten tunable numbers of the model, stored in the
 * "lucia_potok" prefs. Defaults are the values that were hardcoded in
 * [PotokHeart.tick] before this object existed.
 *
 * The service calls tick() every minute, so the values are cached in a
 * process-wide [Config]: SharedPreferences is read once, and the cache is
 * dropped by the prefs listener when any `cfg_` key changes (the screen
 * writes through [Config.save], which invalidates too). Model-state writes
 * ("state", "initiative_*") do not touch the cache.
 */
object PotokPrefs {
    private const val PREFIX = "cfg_"
    const val KEY_BASE_CURIOSITY = "cfg_base_curiosity"
    const val KEY_BASE_ANXIETY = "cfg_base_anxiety"
    const val KEY_BASE_SOCIAL = "cfg_base_social"
    const val KEY_BASE_UNFINISHED = "cfg_base_unfinished"
    const val KEY_BASE_FATIGUE = "cfg_base_fatigue"
    const val KEY_TAU_CURIOSITY = "cfg_tau_curiosity"
    const val KEY_TAU_ANXIETY = "cfg_tau_anxiety"
    const val KEY_TAU_SOCIAL = "cfg_tau_social"
    const val KEY_TAU_UNFINISHED = "cfg_tau_unfinished"
    const val KEY_TAU_FATIGUE = "cfg_tau_fatigue"
    const val KEY_TRIP_CURIOSITY = "cfg_trip_curiosity"
    const val KEY_RELEASE_CURIOSITY = "cfg_release_curiosity"
    const val KEY_TRIP_ANXIETY = "cfg_trip_anxiety"
    const val KEY_RELEASE_ANXIETY = "cfg_release_anxiety"
    const val KEY_TRIP_SOCIAL = "cfg_trip_social"
    const val KEY_RELEASE_SOCIAL = "cfg_release_social"
    const val KEY_TRIP_UNFINISHED = "cfg_trip_unfinished"
    const val KEY_RELEASE_UNFINISHED = "cfg_release_unfinished"

    /** Base levels: 0..1; curiosity and fatigue leave room for their added terms. */
    const val MAX_BASE_CURIOSITY = 0.66   // + 0.34 * energy
    const val MAX_BASE_FATIGUE = 0.36     // + 0.42 circadian + 0.08 low energy + 0.14 groggy
    /** Time constants in hours. 0.5..12; fatigue also allows 0 = instant. */
    const val MIN_TAU = 0.5
    const val MAX_TAU = 12.0

    data class Config(
        val baseCuriosity: Double = 0.36,
        val baseAnxiety: Double = 0.12,
        val baseSocial: Double = 0.60,
        val baseUnfinished: Double = 0.30,
        val baseFatigue: Double = 0.12,
        val tauCuriosity: Double = 3.0,
        val tauAnxiety: Double = 1.5,
        val tauSocial: Double = 6.0,
        val tauUnfinished: Double = 4.0,
        /** 0 = fatigue follows its target at once (the original behaviour). */
        val tauFatigue: Double = 0.0,
        // [E-hvosty-potoka] Пороги каналов — данные (были константами в rules).
        val tripCuriosity: Double = 0.58,
        val releaseCuriosity: Double = 0.44,
        val tripAnxiety: Double = 0.60,
        val releaseAnxiety: Double = 0.42,
        val tripSocial: Double = 0.55,
        val releaseSocial: Double = 0.38,
        val tripUnfinished: Double = 0.25,
        val releaseUnfinished: Double = 0.20,
    ) {
        fun isDefault(): Boolean = this == Config()
    }

    @Volatile
    private var cache: Config? = null

    fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PotokHeart.PREFS, Context.MODE_PRIVATE)

    /** Cached config; reads prefs at most once per change. Never returns null. */
    fun get(context: Context): Config {
        cache?.let { return it }
        val p = prefs(context)
        p.registerOnSharedPreferenceChangeListener { _, key ->
            if (key != null && key.startsWith(PREFIX)) cache = null
        }
        val loaded = Config(
            baseCuriosity = p.getFloat(KEY_BASE_CURIOSITY, 0.36f).toDouble(),
            baseAnxiety = p.getFloat(KEY_BASE_ANXIETY, 0.12f).toDouble(),
            baseSocial = p.getFloat(KEY_BASE_SOCIAL, 0.60f).toDouble(),
            baseUnfinished = p.getFloat(KEY_BASE_UNFINISHED, 0.30f).toDouble(),
            baseFatigue = p.getFloat(KEY_BASE_FATIGUE, 0.12f).toDouble(),
            tauCuriosity = p.getFloat(KEY_TAU_CURIOSITY, 3.0f).toDouble(),
            tauAnxiety = p.getFloat(KEY_TAU_ANXIETY, 1.5f).toDouble(),
            tauSocial = p.getFloat(KEY_TAU_SOCIAL, 6.0f).toDouble(),
            tauUnfinished = p.getFloat(KEY_TAU_UNFINISHED, 4.0f).toDouble(),
            tauFatigue = p.getFloat(KEY_TAU_FATIGUE, 0f).toDouble(),
            tripCuriosity = p.getFloat(KEY_TRIP_CURIOSITY, 0.58f).toDouble(),
            releaseCuriosity = p.getFloat(KEY_RELEASE_CURIOSITY, 0.44f).toDouble(),
            tripAnxiety = p.getFloat(KEY_TRIP_ANXIETY, 0.60f).toDouble(),
            releaseAnxiety = p.getFloat(KEY_RELEASE_ANXIETY, 0.42f).toDouble(),
            tripSocial = p.getFloat(KEY_TRIP_SOCIAL, 0.55f).toDouble(),
            releaseSocial = p.getFloat(KEY_RELEASE_SOCIAL, 0.38f).toDouble(),
            tripUnfinished = p.getFloat(KEY_TRIP_UNFINISHED, 0.25f).toDouble(),
            releaseUnfinished = p.getFloat(KEY_RELEASE_UNFINISHED, 0.20f).toDouble(),
        )
        cache = loaded
        return loaded
    }

    /** Persist all ten values; applied by the next tick (the cache is dropped). */
    fun save(context: Context, cfg: Config) {
        prefs(context).edit()
            .putFloat(KEY_BASE_CURIOSITY, cfg.baseCuriosity.toFloat())
            .putFloat(KEY_BASE_ANXIETY, cfg.baseAnxiety.toFloat())
            .putFloat(KEY_BASE_SOCIAL, cfg.baseSocial.toFloat())
            .putFloat(KEY_BASE_UNFINISHED, cfg.baseUnfinished.toFloat())
            .putFloat(KEY_BASE_FATIGUE, cfg.baseFatigue.toFloat())
            .putFloat(KEY_TAU_CURIOSITY, cfg.tauCuriosity.toFloat())
            .putFloat(KEY_TAU_ANXIETY, cfg.tauAnxiety.toFloat())
            .putFloat(KEY_TAU_SOCIAL, cfg.tauSocial.toFloat())
            .putFloat(KEY_TAU_UNFINISHED, cfg.tauUnfinished.toFloat())
            .putFloat(KEY_TAU_FATIGUE, cfg.tauFatigue.toFloat())
            .putFloat(KEY_TRIP_CURIOSITY, cfg.tripCuriosity.toFloat())
            .putFloat(KEY_RELEASE_CURIOSITY, cfg.releaseCuriosity.toFloat())
            .putFloat(KEY_TRIP_ANXIETY, cfg.tripAnxiety.toFloat())
            .putFloat(KEY_RELEASE_ANXIETY, cfg.releaseAnxiety.toFloat())
            .putFloat(KEY_TRIP_SOCIAL, cfg.tripSocial.toFloat())
            .putFloat(KEY_RELEASE_SOCIAL, cfg.releaseSocial.toFloat())
            .putFloat(KEY_TRIP_UNFINISHED, cfg.tripUnfinished.toFloat())
            .putFloat(KEY_RELEASE_UNFINISHED, cfg.releaseUnfinished.toFloat())
            .apply()
        cache = null
    }
}