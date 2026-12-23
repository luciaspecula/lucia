package com.openminis.app.agent.potok

import android.content.Context
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.math.exp

/**
 * Behavioural tests for the Potok drive model ([PotokHeart]): exponential
 * decay per tick, clamping, the catch-up in snapshot(), the owner events and
 * the arm/fire/release trigger. Runs on Robolectric only for a real
 * SharedPreferences — no network, no clock (every tick passes its own time).
 */
@RunWith(RobolectricTestRunner::class)
class PotokHeartBehaviourTest {

    private val hour = 3_600_000L
    private lateinit var heart: PotokHeart

    @Before
    fun setUp() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences(PotokHeart.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        // PotokPrefs keeps a static cache: a test that saves a config must not
        // leak it into the next one. Start every test from the defaults.
        PotokPrefs.save(ctx, PotokPrefs.Config())
        heart = PotokHeart(ctx)
    }

    @After
    fun tearDown() {
        PotokPrefs.save(RuntimeEnvironment.getApplication(), PotokPrefs.Config())
    }

    private fun drive(c: PotokHeart.Channel) = heart.drives[c]!!

    // ── tick: exponential approach ────────────────────────────────────────

    @Test
    fun `first tick only records the time and moves nothing`() {
        val before = heart.drives.toMap()
        heart.tick(nowMs = 1_000_000L)
        assertEquals(before, heart.drives.toMap())
    }

    @Test
    fun `curiosity moves by alpha = 1 - exp(-dt over tau) toward its target`() {
        val cfg = PotokPrefs.Config()
        heart.tick(nowMs = 1_000_000L)
        val start = drive(PotokHeart.Channel.CURIOSITY)
        heart.tick(nowMs = 1_000_000L + 3 * hour, energy = 0.5)

        val target = cfg.baseCuriosity + 0.34 * 0.5
        val alpha = 1 - exp(-3.0 / cfg.tauCuriosity)
        assertEquals(start + (target - start) * alpha, drive(PotokHeart.Channel.CURIOSITY), 1e-4)
    }

    @Test
    fun `after one time constant the drive has closed about 63 percent of the gap`() {
        heart.tick(nowMs = 1_000_000L)
        val start = drive(PotokHeart.Channel.SOCIAL)
        heart.tick(nowMs = 1_000_000L + 6 * hour, energy = 0.5) // tauSocial = 6h
        val moved = drive(PotokHeart.Channel.SOCIAL) - start
        val gap = PotokPrefs.Config().baseSocial - start
        assertEquals(1 - exp(-1.0), moved / gap, 0.01)
    }

    @Test
    fun `a long sleep lands on the target`() {
        heart.tick(nowMs = 1_000_000L)
        heart.tick(nowMs = 1_000_000L + 1000 * hour, energy = 0.0)
        val target = PotokPrefs.Config().let { it.baseCuriosity + 0.0 }
        assertEquals(target, drive(PotokHeart.Channel.CURIOSITY), 1e-3)
        assertEquals(PotokPrefs.Config().baseSocial, drive(PotokHeart.Channel.SOCIAL), 1e-3)
    }

    @Test
    fun `a zero or negative interval changes nothing`() {
        heart.tick(nowMs = 5 * hour)
        val before = heart.drives.toMap()
        heart.tick(nowMs = 5 * hour)
        heart.tick(nowMs = 5 * hour - 1)
        assertEquals(before, heart.drives.toMap())
    }

    @Test
    fun `drives outside 0 to 1 are clamped by the tick`() {
        heart.tick(nowMs = 1_000_000L)
        heart.drives[PotokHeart.Channel.ANXIETY] = 5.0
        heart.drives[PotokHeart.Channel.UNFINISHED] = -3.0
        heart.tick(nowMs = 1_000_000L + hour)
        for (v in heart.drives.values) {
            assertTrue("drive $v in range", v >= 0.0 && v <= 1.0)
        }
    }

    // ── owner events ──────────────────────────────────────────────────────

    @Test
    fun `noteContact zeroes social and disarms it`() {
        heart.drives[PotokHeart.Channel.SOCIAL] = 0.95
        heart.noteContact()
        assertEquals(0.0, drive(PotokHeart.Channel.SOCIAL), 0.0)

        // Back above the trip point without falling under release: must not fire.
        heart.drives[PotokHeart.Channel.SOCIAL] = 0.95
        assertNotEquals(PotokHeart.Channel.SOCIAL, heart.arbitrate())
    }

    @Test
    fun `noteFinished drops unfinished to at most 0_05 and never raises it`() {
        heart.drives[PotokHeart.Channel.UNFINISHED] = 0.8
        heart.noteFinished()
        assertEquals(0.05, drive(PotokHeart.Channel.UNFINISHED), 1e-9)

        heart.drives[PotokHeart.Channel.UNFINISHED] = 0.01
        heart.noteFinished()
        assertEquals(0.01, drive(PotokHeart.Channel.UNFINISHED), 1e-9)
    }

    @Test
    fun `noteCuriosity adds the delta and clamps to 0 to 1`() {
        heart.drives[PotokHeart.Channel.CURIOSITY] = 0.40
        heart.noteCuriosity(0.06)
        assertEquals(0.46, drive(PotokHeart.Channel.CURIOSITY), 1e-9)

        heart.noteCuriosity(5.0)
        assertEquals(1.0, drive(PotokHeart.Channel.CURIOSITY), 0.0)

        heart.noteCuriosity(-5.0)
        assertEquals(0.0, drive(PotokHeart.Channel.CURIOSITY), 0.0)
    }

    // ── arbitrate: arm / fire / release ───────────────────────────────────

    @Test
    fun `a hot drive fires once then waits to fall under release`() {
        heart.drives[PotokHeart.Channel.SOCIAL] = 0.90
        assertEquals(PotokHeart.Channel.SOCIAL, heart.arbitrate())
        assertNull("same hot drive must not fire twice", heart.arbitrate())

        // Between release and trip: still disarmed.
        heart.drives[PotokHeart.Channel.SOCIAL] = 0.50
        assertNull(heart.arbitrate())

        // Under release: armed again, but below trip so still silent.
        heart.drives[PotokHeart.Channel.SOCIAL] = 0.30
        assertNull(heart.arbitrate())

        heart.drives[PotokHeart.Channel.SOCIAL] = 0.90
        assertEquals(PotokHeart.Channel.SOCIAL, heart.arbitrate())
    }

    @Test
    fun `a drive under its trip never fires`() {
        for (c in PotokHeart.Channel.values()) heart.drives[c] = 0.0
        assertNull(heart.arbitrate())
        heart.drives[PotokHeart.Channel.CURIOSITY] = 0.57 // trip is 0.58
        assertNull(heart.arbitrate())
    }

    @Test
    fun `a curiosity boost makes curiosity outrank social`() {
        for (c in PotokHeart.Channel.values()) heart.drives[c] = 0.0
        heart.drives[PotokHeart.Channel.SOCIAL] = 0.70
        heart.drives[PotokHeart.Channel.CURIOSITY] = 0.70
        assertEquals(PotokHeart.Channel.CURIOSITY, heart.arbitrate())
    }

    @Test
    fun `a high fatigue level vetoes every drive`() {
        // The UI caps base fatigue at 0.36, but the model itself only clamps
        // the result: a stored 1.0 makes fatigue 1.0 >= the 0.82 veto.
        PotokPrefs.save(RuntimeEnvironment.getApplication(), PotokPrefs.Config(baseFatigue = 1.0))
        heart.tick(nowMs = 1_000_000L)
        heart.tick(nowMs = 1_000_000L + hour)
        for (c in PotokHeart.Channel.values()) heart.drives[c] = 1.0
        assertNull(heart.arbitrate())
        assertTrue(heart.snapshot().getDouble("fatigue") >= 0.82)
    }

    // ── snapshot ──────────────────────────────────────────────────────────

    @Test
    fun `snapshot catches up with the clock instead of freezing`() {
        val now = System.currentTimeMillis()
        heart.tick(nowMs = now - 10 * hour)
        heart.noteCuriosity(0.6) // curiosity now at 1.0, stored
        val snap = heart.snapshot()
        // Without the catch-up tick the snapshot would still report 1.0.
        val c = snap.getDouble("curiosity")
        assertTrue("curiosity decayed in snapshot, got $c", c < 0.8 && c > 0.3)
    }

    @Test
    fun `snapshot reports all five values rounded to two decimals`() {
        heart.tick(nowMs = 1_000_000L)
        val snap = heart.snapshot()
        for (k in listOf("curiosity", "anxiety", "social", "unfinished", "fatigue")) {
            assertTrue(snap.has(k))
            val v = snap.getDouble(k)
            assertTrue("$k=$v", v >= 0.0 && v <= 1.0)
            assertEquals("$k rounded", Math.round(v * 100).toDouble() / 100.0, v, 0.0)
        }
        assertNotNull(snap.toString())
    }

    // ── circadian ─────────────────────────────────────────────────────────

    @Test
    fun `circadian term stays within 0 to 1 and spans most of the range over two days`() {
        // tauFatigue = 0 by default, so fatigue = 0.12 + 0.42 * circadian
        // when energy is 1 and she is not groggy.
        val base = PotokPrefs.Config().baseFatigue
        val start = System.currentTimeMillis() - 48 * hour
        heart.tick(nowMs = start)
        var min = 1.0
        var max = 0.0
        for (i in 1..192) {
            heart.tick(nowMs = start + i * 15 * 60 * 1000L, energy = 1.0)
            val circ = (heart.fatigue - base) / 0.42
            assertTrue("circ=$circ", circ >= -1e-6 && circ <= 1.0 + 1e-6)
            min = minOf(min, circ)
            max = maxOf(max, circ)
        }
        assertTrue("night low $min", min < 0.05)
        assertTrue("night high $max", max > 0.95)
    }

    @Test
    fun `low energy and grogginess raise fatigue`() {
        heart.tick(nowMs = 1_000_000L)
        heart.tick(nowMs = 1_000_000L + 60_000L, energy = 1.0, groggy = false)
        val fresh = heart.fatigue
        heart.tick(nowMs = 1_000_000L + 120_000L, energy = 0.0, groggy = true)
        assertTrue(heart.fatigue > fresh)
        assertFalse(heart.fatigue > 1.0)
    }
    // ── [T-potok-dream] nudge: обратное влияние сна ───────────────────────

    @Test
    fun `nudge moves a drive, clamps to zero and one and persists to a fresh heart`() {
        drive(PotokHeart.Channel.CURIOSITY).let { assertEquals(0.40, it, 1e-9) }
        heart.nudge(PotokHeart.Channel.CURIOSITY, 0.16)
        assertEquals(0.56, drive(PotokHeart.Channel.CURIOSITY), 1e-9)
        heart.nudge(PotokHeart.Channel.SOCIAL, -5.0)
        assertEquals(0.0, drive(PotokHeart.Channel.SOCIAL), 1e-9)
        heart.nudge(PotokHeart.Channel.ANXIETY, 5.0)
        assertEquals(1.0, drive(PotokHeart.Channel.ANXIETY), 1e-9)
        heart.nudge(PotokHeart.Channel.UNFINISHED, Double.NaN)
        assertEquals(0.10, drive(PotokHeart.Channel.UNFINISHED), 1e-9)

        val fresh = PotokHeart(RuntimeEnvironment.getApplication())
        assertEquals(0.56, fresh.drives[PotokHeart.Channel.CURIOSITY]!!, 1e-9)
        assertEquals(0.0, fresh.drives[PotokHeart.Channel.SOCIAL]!!, 1e-9)
    }

    @Test
    fun `after nudge a channel above its trip fires as usual`() {
        heart.drives[PotokHeart.Channel.CURIOSITY] = 0.30
        assertNull(heart.arbitrate())
        heart.nudge(PotokHeart.Channel.CURIOSITY, 0.40) // 0.70 > trip 0.58
        assertEquals(PotokHeart.Channel.CURIOSITY, heart.arbitrate())
    }

    // ── калибровка 22.12: оживлённые каналы ───────────────────────────────

    @Test
    fun `anxiety rises during a long silence and cools after contact`() {
        val now = 1_000_000L
        heart.noteContact(nowMs = now)
        heart.tick(nowMs = now)                    // first tick only records the time
        heart.tick(nowMs = now + 25L * hour)       // сутки без вестей: добавка +0.5
        assertTrue(
            "anxiety ${drive(PotokHeart.Channel.ANXIETY)} >= trip ${heart.tripOf(PotokHeart.Channel.ANXIETY)}",
            drive(PotokHeart.Channel.ANXIETY) >= heart.tripOf(PotokHeart.Channel.ANXIETY),
        )

        heart.noteContact(nowMs = now + 25L * hour) // Денис написал — часы тишины сброшены
        heart.tick(nowMs = now + 27L * hour)        // 2 ч: тревога остывает (tau 1.5 ч)
        assertTrue(
            "after contact anxiety falls below trip",
            drive(PotokHeart.Channel.ANXIETY) < heart.tripOf(PotokHeart.Channel.ANXIETY),
        )
    }

    @Test
    fun `armed and peak survive a restart so a fired channel does not fire again`() {
        heart.drives[PotokHeart.Channel.CURIOSITY] = 0.95
        assertEquals(PotokHeart.Channel.CURIOSITY, heart.arbitrate())

        val reloaded = PotokHeart(RuntimeEnvironment.getApplication())
        assertNull("fired channel stays disarmed after reload", reloaded.arbitrate())
    }

    @Test
    fun `unfinished regrows from noteFinished and its trip is now reachable`() {
        val trip = heart.tripOf(PotokHeart.Channel.UNFINISHED)
        assertTrue("unfinished trip $trip must be reachable from base 0.30", trip < 0.30)

        heart.drives[PotokHeart.Channel.UNFINISHED] = 0.05   // noteFinished
        heart.tick(nowMs = 1_000_000L)
        heart.tick(nowMs = 1_000_000L + 7 * hour)            // ~6,4 ч до порога
        assertTrue(
            "unfinished ${drive(PotokHeart.Channel.UNFINISHED)} >= trip $trip",
            drive(PotokHeart.Channel.UNFINISHED) >= trip,
        )
    }

    @Test
    fun `trip thresholds come from the config, not the code`() {
        assertEquals(0.58, heart.tripOf(PotokHeart.Channel.CURIOSITY), 1e-6)
        PotokPrefs.save(RuntimeEnvironment.getApplication(), PotokPrefs.Config().copy(tripSocial = 0.90))
        assertEquals(0.90, heart.tripOf(PotokHeart.Channel.SOCIAL), 1e-6)
    }

    @Test
    fun `tick remembers the last energy and defaults to it`() {
        heart.tick(nowMs = 1_000_000L)
        assertEquals(0.5, heart.lastEnergy, 1e-9)
        heart.tick(nowMs = 1_000_000L + hour, energy = 1.0)
        assertEquals(1.0, heart.lastEnergy, 1e-9)
        // следующий тик без аргумента берёт последнюю энергию, а не 0.5
        heart.tick(nowMs = 1_000_000L + 2 * hour)
        assertEquals(1.0, heart.lastEnergy, 1e-9)
    }
}
