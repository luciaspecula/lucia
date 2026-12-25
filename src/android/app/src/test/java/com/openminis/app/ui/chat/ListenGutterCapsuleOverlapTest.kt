package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-listen-gutter-vs-capsule] The floating read-replies capsule and the
 * per-message Listen button share the bottom-end corner: the capsule rests
 * 12dp above the list's bottom edge, 16dp from the side, and the gutter
 * button lives in the same right column. Without a reserve a long last
 * message put its speaker glyph right against the round capsule (reported
 * 25.12 — two speaker icons stacked).
 *
 * The fix reserves the capsule's strip at the bottom of the chat list while
 * the capsule is on screen — the same mechanism the floating tool bar uses.
 * A layout property of ChatScreen, so it is checked on the source (same
 * approach as [ToolbarGapTest]).
 */
class ListenGutterCapsuleOverlapTest {

    private val screen: String get() = ProductionSources.read("ui/chat/ChatScreen.kt")

    @Test
    fun `the capsule strip is reserved while the capsule is on screen`() {
        val s = screen
        assertTrue(
            "capsule visibility must include enabled / speaking / synthesizing",
            s.contains("VoiceOutputState.isEnabled.collectAsState()") &&
                s.contains("VoiceOutputState.isSpeaking.collectAsState()") &&
                s.contains("VoiceOutputState.isSynthesizing.collectAsState()"),
        )
        assertTrue(
            "reserve must be 12dp inset + 40dp circle + 8dp gap",
            s.contains("val capsuleReserve = if (capsuleOnScreen) 60.dp else 0.dp"),
        )
        assertTrue(
            "the reserve must be added to the list's bottomReserve",
            s.contains(") + capsuleReserve"),
        )
    }

    @Test
    fun `the 60dp reserve matches the capsule's geometry`() {
        // Capsule geometry: 40dp circle, bottom inset 12dp, 8dp breathing room.
        assertEquals(60, 40 + 12 + 8)
        val capsule = ProductionSources.read("ui/chat/voice/SpeechPlayerCapsule.kt")
        assertTrue("compact capsule is a 40dp circle", capsule.contains(".size(40.dp)"))
        assertTrue(
            "capsule rests 12dp above the list bottom",
            capsule.contains("padding(end = 16.dp, bottom = 12.dp + animatedLift)"),
        )
    }
}
