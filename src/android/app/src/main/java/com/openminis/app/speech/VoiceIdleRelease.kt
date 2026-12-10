package com.openminis.app.speech

import android.os.Handler
import android.os.Looper

/**
 * [T-lucia-voice-b1] Wave B1 — the ONE idle-release timer for voice engines.
 *
 * Before consolidation this policy lived only in [VoiceManager] (arm a
 * Handler post, re-arm while busy, release when idle), while the playback
 * layer's [TextToSpeechManager] inside [ReadAloudPlayer] stayed bound for the
 * whole player lifetime. Both now share this implementation:
 *
 *  - [arm] (re)schedules the check [idleMs] after the last activity;
 *  - when the timer fires and [isBusy] is true (an utterance is still queued
 *    or in flight) the check RE-ARMS instead of cutting the utterance;
 *  - otherwise [onRelease] runs exactly once per idle window;
 *  - [cancel] drops the pending check (mode OFF / player shutdown).
 *
 * Main-thread confined, like the engines it guards. Cheap: just a Handler
 * and a Runnable — safe to construct eagerly anywhere.
 */
internal class VoiceIdleRelease(
    private val idleMs: Long = VoiceManager.IDLE_SHUTDOWN_MS,
    private val isBusy: () -> Boolean,
    private val onRelease: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    private val check = Runnable {
        if (isBusy()) {
            // Still speaking (long reply) — check again later, don't cut it.
            arm()
        } else {
            onRelease()
        }
    }

    /** (Re)arm the idle window from now. */
    fun arm() {
        main.removeCallbacks(check)
        main.postDelayed(check, idleMs)
    }

    /** Drop any pending check; nothing will be released until [arm] again. */
    fun cancel() {
        main.removeCallbacks(check)
    }
}
