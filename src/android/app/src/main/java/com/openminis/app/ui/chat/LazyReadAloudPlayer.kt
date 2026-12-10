package com.openminis.app.ui.chat

import android.content.Context
import com.openminis.app.speech.ReadAloudPlayer

/**
 * [T-android-selection-readaloud][T-lucia-voice-b1] Defers [ReadAloudPlayer]
 * construction until something is actually spoken.
 *
 * Wave B1: the player is created through the [com.openminis.app.speech.VoiceManager]
 * facade (the single creation point for the playback layer) and is itself
 * cheap now — its system TTS engine binds lazily on the first utterance and
 * is idle-released by the facade's shared idle policy. This wrapper still
 * defers the player's scope/channel allocation for the large majority of
 * sessions that never use the selection toolbar / gutter Read Aloud action.
 * [shutdown] is safe to call when nothing was ever created.
 */
internal class LazyReadAloudPlayer(context: Context) {

    private val appContext = context.applicationContext

    @Volatile
    private var player: ReadAloudPlayer? = null

    /**
     * Speak [text] sentence by sentence, stopping anything already in flight.
     *
     * Only the explicit long-press actions call this, so read-replies is
     * switched on (and un-muted) first — otherwise, with the default settings,
     * the player drops the text silently. [T-android-readaloud-menu-enable]
     */
    fun speak(text: String) {
        if (text.isBlank()) return
        com.openminis.app.speech.VoiceOutputState.activateForExplicitReadAloud()
        val p = player ?: synchronized(this) {
            player ?: com.openminis.app.speech.VoiceManager.createReadAloudPlayer(appContext)
                .also { player = it }
        }
        p.speak(text)
    }

    /**
     * [T-listen-gutter-button] Whether the underlying player (if ever built)
     * is currently speaking. Cheap, synchronous, never binds an engine — the
     * per-message "Прослушать" gutter button polls this while a message is
     * playing so its Pause icon flips back to VolumeUp when playback ends.
     */
    fun isSpeakingNow(): Boolean = player?.isSpeaking?.value ?: false

    /**
     * [T-android-readaloud-stop-stale] Stop whatever is currently being read.
     *
     * Deliberately does NOT bind an engine: if nothing has ever been spoken
     * there is nothing to stop, and constructing a TTS engine here would undo
     * the whole point of the lazy player (an unused ChatScreen never binds
     * one). Idempotent and safe to call on every new reply.
     */
    fun stop() {
        player?.stop()
    }

    /** Release the engine if one was ever bound. Idempotent. */
    fun shutdown() {
        synchronized(this) {
            player?.shutdown()
            player = null
        }
    }
}
