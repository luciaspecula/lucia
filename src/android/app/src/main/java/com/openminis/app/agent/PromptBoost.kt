package com.openminis.app.agent

import android.content.Context
import java.security.MessageDigest

/**
 * [T-frontier-boost] Frontier prompt boost: a deterministic, versioned set of
 * text transforms over the BASE harness prompt (the big `buildSystemPrompt`
 * body in ChatViewModel). Frontier models follow calmly-stated rules; the
 * shouting ("IMPORTANT:", "NEVER", "MUST", «НИКОГДА») and duplicated warning
 * prose that weak models need only burns attention and tokens for them.
 *
 * Scope discipline (agreed with Denis):
 *  - This is a transform over the HARNESS STRUCTURE, never over personality.
 *    SOUL.md / GLOBAL.md are model-independent and are injected as-is AFTER
 *    the base — boost never sees or touches them.
 *  - What stays: goals, success criteria, the "why" behind a rule, resource
 *    signals (limits, sizes, costs), and boundaries.
 *  - What goes: emphasis prefixes, ALL-CAPS modal shouting, bold-markdown
 *    emphasis, exact duplicate warning lines, runaway blank space.
 *
 * SAFETY-GUARD: lines carrying safety semantics are NEVER rewritten — secret
 * handling (never echo env values), permissions / confirmation gates,
 * irreversible / destructive actions, the minis:// action-vs-resource rule,
 * percent-encoding. Only their DUPLICATES may collapse (the rule itself is
 * always kept once). The guard is deliberately conservative: over-protecting
 * a line costs a few tokens, under-protecting one costs a leaked key.
 *
 * [boost] is a pure function: same input → same output, byte-for-byte. No
 * clock, no randomness, no iteration over unordered collections. That is what
 * makes the boosted base byte-stable across a session (prompt-cache prefix).
 */
object PromptBoost {

    /** Bump when any rule changes semantics; stored artifacts regen on mismatch. */
    const val RULES_VERSION = 2

    /** Per-model prompt mode values (ModelOverrides.promptMode). null = normal. */
    const val MODE_NORMAL = "normal"
    const val MODE_BOOST = "boost"

    /** Safe parse of a persisted/wire mode string; unknown values mean normal. */
    fun normalizeMode(raw: String?): String =
        if (raw != null && raw.trim().equals(MODE_BOOST, ignoreCase = true)) MODE_BOOST else MODE_NORMAL

    /**
     * Substrings (lowercased match) that mark a line as safety-critical.
     * A protected line passes through every emphasis/prose rule unchanged.
     */
    private val guardMarkers = listOf(
        // secrets / env values
        "never echo", "printenv", "echo $", "env var", "environment variable",
        "api key", "apikey", "api_key", "secret", "password", "credential",
        "sensitive", "секрет", "парол",
        // permissions / confirmation gates
        "permission", "permission_denied", "confirm", "подтвержд", "разрешени",
        // irreversible / destructive
        "irreversible", "destructive", "delete", "erase", "read-only", "read only",
        "необратим",
        // minis:// action-vs-resource + percent-encoding
        "percent-encode", "percent-encoded", "percent encode",
        "minis:// action", "action url", "action-vs-resource", "deep link", "not web",
    )

    /** True when the line carries a rule the boost must not weaken. */
    fun isProtected(line: String): Boolean {
        val l = line.lowercase()
        return guardMarkers.any { l.contains(it) }
    }

    /** Apply a per-line transform, skipping safety-guarded lines. */
    private fun mapUnprotectedLines(text: String, f: (String) -> String): String =
        text.lines().joinToString("\n") { line -> if (isProtected(line)) line else f(line) }

    /**
     * De-shout one ALL-CAPS modal token, keeping the rule's meaning and the
     * sentence's capitalization. "NEVER end a turn" → "Never end a turn";
     * "you MUST redirect" → "you must redirect".
     */
    private fun deshoutToken(line: String, shout: String, plain: String): String =
        Regex("\\b" + Regex.escape(shout) + "\\b").replace(line) { m ->
            val before = line.substring(0, m.range.first).trimEnd()
            val atSentenceStart = before.isEmpty() ||
                before.last() in ".!?:" ||
                before.endsWith("-") || before.endsWith("—")
            if (atSentenceStart) plain.replaceFirstChar { it.uppercaseChar() } else plain
        }

    data class Rule(
        val id: String,
        val summary: String,
        val transform: (String) -> String,
    )

    /**
     * Ordered, versioned rule list. Order is load-bearing: prefixes are
     * stripped before de-shouting so "IMPORTANT: NEVER …" collapses cleanly,
     * and dedupe runs last so it sees the final normalized wording.
     */
    val rules: List<Rule> = listOf(
        // [T-frontier-boost-v2] Section compaction: the v1 boost only removed
        // emphasis, leaving the giant CLI/minis/file-guideline catalogs intact
        // (Denis: "космическая портянка с каждым запросом"). Collapse the big
        // reference sections to terse equivalents; keep every boundary rule
        // (permissions confirm, percent-encode, action-vs-resource, env traps).
        Rule(
            id = "compact_android_catalog",
            summary = "Android/minis CLI catalog → one-line list + --help (keep confirm/scheduled gotchas)",
        ) { text ->
            text.replace(
                Regex("Android framework commands[\\s\\S]*?(?=Interactive terminal)"),
                """Android CLIs (android-*, on PATH, --help for details; JSON out; permission_denied → Settings → Permissions):
alarm, calendar, clipboard, contacts, device, location, notification, open, photos, player, speak, speech, weather, shizuku-cli, a11y-cli.
minis-open <url|path>: in-app preview. minis-sessions-cli: chat history (list/search/messages --id). minis-model-use: other models (list/run; --help). minis-config: settings get/set (writes need user confirmation). minis-scheduled: timed tasks (create --after/--interval/--time; crontab/at die when suspended — use this; target follow-up returns here; --help).

""",
            )
        },
        Rule(
            id = "compact_minis_block",
            summary = "minis:// scheme + display/encode/inline prose → terse rules (boundaries kept)",
        ) { text ->
            text.replace(
                Regex("The minis:// URL scheme:[\\s\\S]*?(?=File creation guidelines:)"),
                """minis:// = app-internal, NOT web. Action URLs (settings/open_terminal/views) → Markdown links, never browser_use. Resource URLs → browser ok; relative sub-resources resolve. Percent-encode non-ASCII filenames; tool results give a ready minis_url. Inline media (image/audio/video) via ![desc](minis://...); other files via [name](minis://...). /var/minis/: attachments, workspace, offloads, shared, memory/GLOBAL.md + daily, mounts/<name> (check first for user files).

""",
            )
        },
        Rule(
            id = "compact_file_guidelines",
            summary = "File-creation prose → terse environment traps (all traps kept)",
        ) { text ->
            text.replace(
                Regex("File creation guidelines:[\\s\\S]*?(?=Tool call style:)"),
                """Files: file_write create / file_edit modify (exact old_string, file_read first); shell runs commands, not writes. BusyBox ash: no heredoc/brace-expansion/bash-arrays; commands ≤1000 chars (else script file). ping blocked → curl/wget. Python: apk add py3-* (musl lacks wheels); matplotlib Agg. Background server: redirect > /dev/null 2>&1 & (else SIGPIPE). Search: rg not grep/find; search /var/minis first.

""",
            )
        },
        Rule(
            id = "strip_emphasis_prefix",
            summary = "Drop IMPORTANT:/CRITICAL: prefixes (safety lines kept verbatim)",
        ) { text ->
            mapUnprotectedLines(text) { line ->
                line.replace(Regex("\\b(IMPORTANT|CRITICAL):\\s*"), "")
                    .replace(Regex("(^|[\\s—-])(ВАЖНО|КРИТИЧНО):\\s*"), "$1")
            }
        },
        Rule(
            id = "deshout_modals",
            summary = "NEVER/MUST/ALWAYS/DO NOT and «НИКОГДА/ОБЯЗАТЕЛЬНО/ВСЕГДА» → calm wording, meaning kept",
        ) { text ->
            mapUnprotectedLines(text) { line ->
                var s = line
                // Multi-word tokens first so MUST does not fire inside MUST NOT.
                s = deshoutToken(s, "MUST NOT", "must not")
                s = deshoutToken(s, "DO NOT", "do not")
                s = deshoutToken(s, "NEVER", "never")
                s = deshoutToken(s, "MUST", "must")
                s = deshoutToken(s, "ALWAYS", "always")
                s = deshoutToken(s, "НИКОГДА", "никогда")
                s = deshoutToken(s, "ОБЯЗАТЕЛЬНО", "обязательно")
                s = deshoutToken(s, "ВСЕГДА", "всегда")
                s
            }
        },
        Rule(
            id = "strip_bold_emphasis",
            summary = "Remove **bold** markdown emphasis, keep the text",
        ) { text ->
            mapUnprotectedLines(text) { line ->
                line.replace(Regex("\\*\\*([^*\\n]+)\\*\\*"), "$1")
            }
        },
        Rule(
            id = "dedupe_warning_lines",
            summary = "Collapse exact duplicate long lines (first occurrence wins; safety rules kept once)",
        ) { text ->
            val seen = LinkedHashSet<String>()
            val out = ArrayList<String>()
            for (line in text.lines()) {
                val norm = line.trim().replace(Regex("\\s+"), " ")
                if (norm.length >= 40) {
                    if (!seen.add(norm)) continue  // duplicate prose/warning — drop
                }
                out.add(line)
            }
            out.joinToString("\n")
        },
        Rule(
            id = "collapse_blank_runs",
            summary = "Collapse 3+ consecutive newlines to a single blank line",
        ) { text ->
            text.replace(Regex("\n{3,}"), "\n\n")
        },
    )

    /** Deterministic boost: fold the base through the versioned rule list. */
    fun boost(base: String): String = rules.fold(base) { acc, rule -> rule.transform(acc) }

    /** Ids of rules that actually changed the text — the UI's "what was removed" diff. */
    fun appliedRuleIds(base: String): List<String> {
        val applied = ArrayList<String>()
        var acc = base
        for (rule in rules) {
            val next = rule.transform(acc)
            if (next != acc) applied.add(rule.id)
            acc = next
        }
        return applied
    }

    /** SHA-256 hex of the base text (UTF-8). Change detector for auto-regen. */
    fun baseHash(base: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(base.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

/**
 * [T-frontier-boost] Persistence for the boost artifact.
 *
 * Storage: SharedPreferences "lucia_ui" —
 *  - boost_text            the artifact actually served to boost-mode models
 *  - boost_base_hash       SHA-256 of the base it was generated from
 *  - boost_manual_override true once the user hand-edits the text; pauses
 *                          auto-regen until "Regenerate" clears it
 *  - boost_rules_version   PromptBoost.RULES_VERSION at generation time
 *  - boost_last_base       the last full base seen by buildSystemPrompt, so
 *                          the settings screen can regenerate / show a diff
 *                          without a live ChatViewModel
 *  - boost_last_base_hash  hash of boost_last_base (write-skip marker)
 *
 * Auto-regen contract (resolve): if hash(base) != stored hash (or the artifact
 * is missing/blank/stale-version) AND !manual_override → regen + store.
 * A manual artifact is served verbatim even when the base drifts.
 * Fallback: any failure or blank artifact → the caller's full base, never a
 * broken prompt.
 */
object PromptBoostStore {
    private const val PREFS = "lucia_ui"
    const val KEY_TEXT = "boost_text"
    const val KEY_BASE_HASH = "boost_base_hash"
    const val KEY_MANUAL_OVERRIDE = "boost_manual_override"
    const val KEY_RULES_VERSION = "boost_rules_version"
    const val KEY_LAST_BASE = "boost_last_base"
    const val KEY_LAST_BASE_HASH = "boost_last_base_hash"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Resolve the prompt text for a boost-mode model. Byte-stable: for an
     * unchanged base this is a pure prefs read returning the stored artifact.
     * Never throws; on any problem returns [base] (the fallback contract).
     */
    fun resolve(context: Context, base: String): String = try {
        val p = prefs(context)
        val hash = PromptBoost.baseHash(base)
        // Remember the latest base for the settings screen (regen + rule diff).
        if (p.getString(KEY_LAST_BASE_HASH, "") != hash) {
            p.edit()
                .putString(KEY_LAST_BASE, base)
                .putString(KEY_LAST_BASE_HASH, hash)
                .apply()
        }
        val override = p.getBoolean(KEY_MANUAL_OVERRIDE, false)
        val stored = p.getString(KEY_TEXT, null)
        val storedHash = p.getString(KEY_BASE_HASH, "")
        val storedVersion = p.getInt(KEY_RULES_VERSION, -1)
        val usable = !stored.isNullOrBlank()
        when {
            override && usable -> stored!!
            usable && storedHash == hash && storedVersion == PromptBoost.RULES_VERSION -> stored!!
            else -> {
                val boosted = PromptBoost.boost(base)
                if (boosted.isBlank()) {
                    base
                } else {
                    p.edit()
                        .putString(KEY_TEXT, boosted)
                        .putString(KEY_BASE_HASH, hash)
                        .putInt(KEY_RULES_VERSION, PromptBoost.RULES_VERSION)
                        .putBoolean(KEY_MANUAL_OVERRIDE, false)
                        .apply()
                    boosted
                }
            }
        }
    } catch (_: Exception) {
        base
    }

    /** The stored artifact as-is (no regen), or null when absent/blank. UI read. */
    fun resolveOrNull(context: Context): String? = try {
        prefs(context).getString(KEY_TEXT, null)?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    /** The last full base captured by buildSystemPrompt, or null before first send. */
    fun lastBase(context: Context): String? = try {
        prefs(context).getString(KEY_LAST_BASE, null)?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    fun isManualOverride(context: Context): Boolean = try {
        prefs(context).getBoolean(KEY_MANUAL_OVERRIDE, false)
    } catch (_: Exception) { false }

    fun storedBaseHash(context: Context): String = try {
        prefs(context).getString(KEY_BASE_HASH, "") ?: ""
    } catch (_: Exception) { "" }

    /** Hand-edit from the settings screen: pins the text, pauses auto-regen. */
    fun saveManual(context: Context, text: String) {
        prefs(context).edit()
            .putString(KEY_TEXT, text)
            .putBoolean(KEY_MANUAL_OVERRIDE, true)
            .apply()
    }

    /**
     * "Regenerate" button: drop the manual override and rebuild from [base]
     * (the settings screen passes [lastBase]). Returns the fresh artifact.
     */
    fun regenerate(context: Context, base: String): String {
        val boosted = PromptBoost.boost(base)
        prefs(context).edit()
            .putString(KEY_TEXT, boosted)
            .putString(KEY_BASE_HASH, PromptBoost.baseHash(base))
            .putInt(KEY_RULES_VERSION, PromptBoost.RULES_VERSION)
            .putBoolean(KEY_MANUAL_OVERRIDE, false)
            .apply()
        return boosted
    }
}