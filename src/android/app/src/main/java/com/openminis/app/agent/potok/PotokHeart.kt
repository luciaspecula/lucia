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

    private val rules = mapOf(
        Channel.CURIOSITY to Rule(0.58, 0.44, 1.45),
        // Curiosity outranks social on purpose: the owner asked that the world
        // should not always lose to him (05.12).
        Channel.ANXIETY to Rule(0.60, 0.42, 1.15),
        Channel.SOCIAL to Rule(0.55, 0.38, 1.00),
        Channel.UNFINISHED to Rule(0.62, 0.40, 1.20),
    )

    private val fatigueVeto = 0.82

    private val prefs = context.applicationContext
        .getSharedPreferences("lucia_potok", Context.MODE_PRIVATE)

    var drives: MutableMap<Channel, Double> = mutableMapOf(
        Channel.CURIOSITY to 0.40,
        Channel.ANXIETY to 0.12,
        Channel.SOCIAL to 0.55,
        Channel.UNFINISHED to 0.10,
    )
    var fatigue: Double = 0.22
        private set

    private val armed = mutableMapOf(
        Channel.CURIOSITY to true,
        Channel.ANXIETY to true,
        Channel.SOCIAL to true,
        Channel.UNFINISHED to true,
    )
    private val history = ArrayDeque<Channel>()
    private var lastTickMs = 0L

    init {
        load()
    }

    /**
     * Advances the model. Called by the service on a slow timer (a minute is
     * plenty: the time constants are hours, not seconds).
     */
    fun tick(nowMs: Long = System.currentTimeMillis(), energy: Double = 0.5, groggy: Boolean = false) {
        if (lastTickMs == 0L) {
            lastTickMs = nowMs
            return
        }
        val dtHours = (nowMs - lastTickMs) / 3_600_000.0
        lastTickMs = nowMs
        if (dtHours <= 0) return

        val circ = circadian(nowMs)
        val target = mapOf(
            Channel.CURIOSITY to (0.36 + 0.34 * energy).coerceIn(0.0, 1.0),
            Channel.ANXIETY to 0.12,
            Channel.SOCIAL to 0.42,
            Channel.UNFINISHED to 0.10,
        )
        // Slow here, fast in the Python core: hours, so a phone that slept all
        // night does not wake up at the top of every drive at once.
        val tauHours = mapOf(
            Channel.CURIOSITY to 3.0,
            Channel.ANXIETY to 1.5,
            Channel.SOCIAL to 6.0,
            Channel.UNFINISHED to 4.0,
        )
        for ((channel, tgt) in target) {
            val current = drives[channel] ?: 0.0
            val alpha = 1 - exp(-dtHours / (tauHours[channel] ?: 3.0))
            drives[channel] = (current + (tgt - current) * alpha).coerceIn(0.0, 1.0)
        }
        fatigue = (0.12 + 0.42 * circ + 0.08 * (1 - energy) + if (groggy) 0.14 else 0.0)
            .coerceIn(0.0, 1.0)

        saveThrottled()
    }

    /** What the owner did — resets the social clock, as a real conversation would. */
    fun noteContact() {
        drives[Channel.SOCIAL] = 0.0
        armed[Channel.SOCIAL] = false // must fall below release first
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
        for ((channel, rule) in rules) {
            val value = drives[channel] ?: 0.0
            if (value < rule.release) armed[channel] = true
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
        }
    }

    companion object {
        @Volatile
        private var instance: PotokHeart? = null

        fun get(context: Context): PotokHeart =
            instance ?: synchronized(this) {
                instance ?: PotokHeart(context.applicationContext).also { instance = it }
            }
    }
}