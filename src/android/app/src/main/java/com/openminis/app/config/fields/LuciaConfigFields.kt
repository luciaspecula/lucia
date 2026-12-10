package com.openminis.app.config.fields

import android.content.Context
import com.openminis.app.config.ConfigRegistry
import com.openminis.app.config.ConfigRisk
import com.openminis.app.memory.MemorySettings

/**
 * Lucia wave 8.8: everything we added must be reachable from the chat.
 *
 * A setting the agent cannot touch is a setting the owner has to walk to the
 * UI for — which is how an agreement in conversation turns into a task for
 * later. These fields put Lucia's own switches into the same registry as the
 * rest of the app, so `minis-config set lucia.memory.enabled false` works
 * exactly like `network.tailscale.enabled`.
 *
 * Risk marking is the boundary we agreed on: ordinary toggles are NORMAL and
 * revertable; anything that spends money or erases data is marked HIGH so the
 * confirmation gate keeps asking.
 */
object LuciaConfigFields {

    fun register(r: ConfigRegistry, context: Context) {
        val app = context.applicationContext
        val mem = app.getSharedPreferences("lucia_memory", Context.MODE_PRIVATE)
        val d = MemorySettings()

        r.register(PrefsBoolField(
            "lucia.memory.enabled", "Semantic memory",
            "Recall past turns by meaning and inject them into the prompt. Costs tokens.",
            mem, "enabled", d.enabled,
        ))
        r.register(PrefsBoolField(
            "lucia.memory.autoIndex", "Index new messages",
            "Index messages as they arrive, in the background.",
            mem, "autoIndex", d.autoIndex,
        ))
        r.register(PrefsBoolField(
            "lucia.memory.currentChatOnly", "This chat only",
            "Restrict recall to the current chat instead of every chat.",
            mem, "currentChatOnly", d.currentChatOnly,
        ))
        r.register(PrefsBoolField(
            "lucia.memory.indexAssistant", "Remember my replies",
            "Index assistant replies too, not only the owner's messages.",
            mem, "indexAssistant", d.indexAssistant,
        ))
        r.register(PrefsIntField(
            "lucia.memory.topK", "Fragments per turn",
            "How many recalled fragments may enter the prompt.",
            mem, "topK", d.topK, minValue = 1, maxValue = 40,
        ))
        r.register(PrefsIntField(
            "lucia.memory.maxChars", "Recall budget (chars)",
            "Hard cap on injected characters — the real token guard.",
            mem, "maxChars", d.maxChars, minValue = 200, maxValue = 20000,
        ))
        r.register(PrefsIntField(
            "lucia.memory.maxAgeDays", "Recall depth (days)",
            "Ignore fragments older than this. 0 = no limit.",
            mem, "maxAgeDays", d.maxAgeDays, minValue = 0, maxValue = 3650,
            zeroLabel = "No limit",
        ))
        r.register(PrefsDoubleField(
            "lucia.memory.minSimilarity", "Similarity floor",
            "Cosine floor; below it a fragment is noise, not memory.",
            mem, "minSimilarity", d.minSimilarity, minValue = 0.0, maxValue = 0.95,
        ))
        r.register(PrefsDoubleField(
            "lucia.memory.recencyWeight", "Recency weight",
            "0 = pure meaning, 1 = pure recency.",
            mem, "recencyWeight", d.recencyWeight, minValue = 0.0, maxValue = 1.0,
        ))

        val backup = app.getSharedPreferences("lucia_backup", Context.MODE_PRIVATE)
        r.register(PrefsBoolField(
            "lucia.backup.enabled", "Nightly git backup",
            "Push personality folders and chat packages to a git remote once a day.",
            backup, "enabled", false,
        ))
        r.register(PrefsStringField(
            "lucia.backup.repo", "Backup repository",
            "owner/repo that receives the backup.",
            backup, "repo", "",
            readable = com.openminis.app.config.readable.ConfigReadable(
                com.openminis.app.config.readable.ConfigValueFormatter.Text(),
            ),
        ))
        r.register(PrefsStringField(
            "lucia.backup.branch", "Backup branch",
            "Branch to push to.", backup, "branch", "main",
            readable = com.openminis.app.config.readable.ConfigReadable(
                com.openminis.app.config.readable.ConfigValueFormatter.Text(),
            ),
        ))

        val ui = app.getSharedPreferences("lucia_ui", Context.MODE_PRIVATE)
        r.register(PrefsStringField(
            "lucia.prompt.profile", "Prompt profile",
            "full = complete prompt (iOS parity / rollback); local = compact prompt for the on-device driver (terse rules, faster cold prefill).",
            ui, "prompt_profile", "full",
            readable = com.openminis.app.config.readable.ConfigReadable(
                com.openminis.app.config.readable.ConfigValueFormatter.Text(),
            ),
        ))

        // [T-frontier-boost] The boost artifact lives in the same lucia_ui
        // prefs; exposing it here lets the agent inspect/pin its own harness
        // text via minis-config. Per-model promptMode rides the provider
        // config (models array), not these prefs.
        r.register(PrefsBoolField(
            "lucia.prompt.boost.override", "Boost manual override",
            "true = the stored boost text is hand-pinned; auto-regeneration is paused until Regenerate.",
            ui, "boost_manual_override", false,
        ))
        r.register(PrefsStringField(
            "lucia.prompt.boost.text", "Boost artifact text",
            "The cleaned harness prompt served to models with promptMode=boost. Editing via the UI pins it; setting it here does NOT set the override flag.",
            ui, "boost_text", "",
            readable = com.openminis.app.config.readable.ConfigReadable(
                com.openminis.app.config.readable.ConfigValueFormatter.Text(),
            ),
        ))

        r.register(PrefsStringField(
            "lucia.reflex.mode", "Reflex mode",
            "STRICT (warnings block), SOFT (warnings recorded, action proceeds), OFF (gate disabled).",
            ui, "reflex_mode", "SOFT",
            readable = com.openminis.app.config.readable.ConfigReadable(
                com.openminis.app.config.readable.ConfigValueFormatter.Text(),
            ),
        ))
        r.register(PrefsStringField(
            "lucia.reflex.rules", "Reflex custom rules",
            "One per line: id | WARN/DENY | regex | reason. Added to the default secret/rm/mail rules.",
            ui, "reflex_rules", "",
            readable = com.openminis.app.config.readable.ConfigReadable(
                com.openminis.app.config.readable.ConfigValueFormatter.Text(),
            ),
        ))
        r.register(PrefsStringField(
            "lucia.reflex.prompt", "Reflex warm-layer prompt",
            "Explanation prompt for the warm layer; never a decision.",
            ui, "reflex_prompt", "",
            readable = com.openminis.app.config.readable.ConfigReadable(
                com.openminis.app.config.readable.ConfigValueFormatter.Text(),
            ),
        ))

        val svc = app.getSharedPreferences("minis_service_prefs", Context.MODE_PRIVATE)
        r.register(PrefsBoolField(
            "lucia.overlay.capsule", "Floating capsule",
            "Show the floating tool capsule over other apps. Off: the shade is the surface.",
            svc, "lucia_capsule_enabled", false,
        ))
    }
}
