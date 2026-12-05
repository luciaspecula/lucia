package com.openminis.app.service

import android.content.Context

/**
 * Lucia: the floating capsule is off by default, the shade is the surface.
 *
 * Upstream drew a draggable overlay capsule over other apps (requires
 * SYSTEM_ALERT_WINDOW) to show what the agent is doing. It duplicates the
 * ongoing notification, costs a permission nobody wants to grant, and disappears
 * the moment the screen locks — while the shade row survives all of it.
 *
 * So the capsule stays available but is opt-in. The value lives in the app's own
 * preferences; a future settings row writes the same key.
 */
object OverlayCapsulePref {

    private const val FILE = "lucia_ui"
    private const val KEY = "overlay_capsule_enabled"

    fun enabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, enabled)
            .apply()
    }
}