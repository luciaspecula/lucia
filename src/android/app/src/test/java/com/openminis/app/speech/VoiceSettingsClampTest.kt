package com.openminis.app.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** The single rate/pitch clamp of the voice settings domain: 0.5..2.0. */
class VoiceSettingsClampTest {

    @Test
    fun `rate below the floor is raised to 0_5`() {
        assertEquals(0.5f, VoiceSettings.clampRate(0.1f), 0f)
        assertEquals(0.5f, VoiceSettings.clampRate(0.49f), 0f)
        assertEquals(0.5f, VoiceSettings.clampRate(0f), 0f)
        assertEquals(0.5f, VoiceSettings.clampRate(-3f), 0f)
    }

    @Test
    fun `rate above the ceiling is lowered to 2_0`() {
        assertEquals(2.0f, VoiceSettings.clampRate(2.01f), 0f)
        assertEquals(2.0f, VoiceSettings.clampRate(5f), 0f)
    }

    @Test
    fun `rate inside the range is kept exactly`() {
        assertEquals(0.5f, VoiceSettings.clampRate(0.5f), 0f)
        assertEquals(1.0f, VoiceSettings.clampRate(1.0f), 0f)
        assertEquals(1.25f, VoiceSettings.clampRate(1.25f), 0f)
        assertEquals(2.0f, VoiceSettings.clampRate(2.0f), 0f)
    }

    @Test
    fun `pitch is clamped to the same 0_5 to 2 range`() {
        assertEquals(0.5f, VoiceSettings.clampPitch(0.2f), 0f)
        assertEquals(0.5f, VoiceSettings.clampPitch(-1f), 0f)
        assertEquals(2.0f, VoiceSettings.clampPitch(3.5f), 0f)
        assertEquals(1.0f, VoiceSettings.clampPitch(1.0f), 0f)
        assertEquals(0.75f, VoiceSettings.clampPitch(0.75f), 0f)
    }

    @Test
    fun `clamping is idempotent at both boundaries`() {
        for (v in listOf(0.5f, 0.9f, 1f, 1.7f, 2.0f)) {
            assertEquals(VoiceSettings.clampRate(v), VoiceSettings.clampRate(VoiceSettings.clampRate(v)), 0f)
            assertEquals(VoiceSettings.clampPitch(v), VoiceSettings.clampPitch(VoiceSettings.clampPitch(v)), 0f)
        }
    }

    @Test
    fun `default settings sit inside the range`() {
        val d = VoiceSettings()
        assertEquals(d.rate, VoiceSettings.clampRate(d.rate), 0f)
        assertEquals(d.pitch, VoiceSettings.clampPitch(d.pitch), 0f)
    }
}
