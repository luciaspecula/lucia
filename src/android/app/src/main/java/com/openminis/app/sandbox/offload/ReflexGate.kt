package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.logging.AppLogger
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lucia: the reflex arc.
 *
 * The big model is the cortex: slow, expensive, and able to talk itself into
 * anything. A reflex is what answers before the cortex finishes: does this
 * action leak a secret, does it go outside without being asked, is it
 * irreversible.
 *
 * This layer sits on the **action** boundary — [OffloadGate] — not on thought.
 * Notes, dreams and drafts are never inspected: an immune system that decides
 * what may be written down becomes a censor, and that is a different product.
 *
 * Design rules, learned the hard way in this project:
 *
 *  - **hot path stays dumb.** Rules and regexes only, no model calls: a gate
 *    that costs seconds would be switched off within a day.
 *  - **explainable.** Every verdict carries the rule that produced it, so a
 *    blocked action can be argued with.
 *  - **the owner can turn it off.** [Mode.OFF] disables everything, and the
 *    status says what stopped being checked.
 *  - **journal is private.** Reasons go to `reflex.log` in app storage, never
 *    into the chat.
 */
internal object ReflexGate {

    private const val TAG = "ReflexGate"
    private const val FILE = "lucia_ui"
    private const val KEY_MODE = "reflex_mode"
    private const val KEY_RULES = "reflex_rules"
    private const val KEY_PROMPT = "reflex_prompt"

    enum class Mode { STRICT, SOFT, OFF }

    enum class Decision { ALLOW, WARN, DENY }

    data class Verdict(val decision: Decision, val ruleId: String, val reason: String)

    private val ALLOW = Verdict(Decision.ALLOW, "", "")

    @Volatile
    private var appContext: Context? = null

    /** Called once from the Application; the gate lives below any Activity. */
    fun setContext(context: Context) {
        appContext = context.applicationContext
    }

    /** Default rules: the four things that have actually bitten us. */
    private val DEFAULT_RULES = listOf(
        Rule("secret.github", Decision.DENY, Regex("gh[pousr]_[A-Za-z0-9]{20,}"), "GitHub token in the action"),
        Rule("secret.openai", Decision.DENY, Regex("sk-[A-Za-z0-9]{20,}"), "API key in the action"),
        Rule("secret.tskey", Decision.DENY, Regex("tskey-[a-z]+-[A-Za-z0-9]+"), "Tailscale auth key in the action"),
        Rule("secret.private_key", Decision.DENY, Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"), "private key in the action"),
        Rule(
            "irreversible.rm",
            Decision.WARN,
            Regex("rm\\s+(-[a-zA-Z]*[rf][a-zA-Z]*\\s+)+(/|~|\\\$HOME)"),
            "recursive delete outside a project directory",
        ),
        Rule(
            "outward.mail",
            Decision.WARN,
            Regex("send_mail\\.py.*--to\\s+(?!dpvlasov)"),
            "a letter to someone other than the owner",
        ),
    )

    private data class Rule(
        val id: String,
        val decision: Decision,
        val pattern: Regex,
        val reason: String,
    )

    // ---- settings -------------------------------------------------------

    fun mode(context: Context): Mode {
        val raw = prefs(context).getString(KEY_MODE, Mode.SOFT.name) ?: Mode.SOFT.name
        return runCatching { Mode.valueOf(raw) }.getOrDefault(Mode.SOFT)
    }

    fun setMode(context: Context, mode: Mode) {
        prefs(context).edit().putString(KEY_MODE, mode.name).apply()
        AppLogger.info(TAG, "mode=$mode")
    }

    /** Owner-written rules, one per line: `class | action | regex | reason`. */
    fun customRules(context: Context): String = prefs(context).getString(KEY_RULES, "") ?: ""

    fun setCustomRules(context: Context, text: String) {
        prefs(context).edit().putString(KEY_RULES, text).apply()
    }

    /** Prompt for the warm layer: an explanation, never a decision. */
    fun prompt(context: Context): String = prefs(context).getString(KEY_PROMPT, "") ?: ""

    fun setPrompt(context: Context, text: String) {
        prefs(context).edit().putString(KEY_PROMPT, text).apply()
    }

    // ---- the gate -------------------------------------------------------

    /**
     * Inspects one tool call.
     *
     * [subject] is what the call will do — the argv joined, or the tool name
     * plus its arguments. Only the deciding rule's id is returned, never a copy
     * of the payload: the journal must not become a second leak.
     */
    fun inspect(context: Context, toolName: String, subject: String): Verdict {
        if (mode(context) == Mode.OFF) return ALLOW
        val haystack = "$toolName $subject"
        for (rule in DEFAULT_RULES + parseCustom(context)) {
            if (!rule.pattern.containsMatchIn(haystack)) continue
            val verdict = when {
                rule.decision == Decision.DENY -> Verdict(Decision.DENY, rule.id, rule.reason)
                rule.decision == Decision.WARN && mode(context) == Mode.STRICT ->
                    Verdict(Decision.DENY, rule.id, rule.reason)
                else -> Verdict(Decision.WARN, rule.id, rule.reason)
            }
            journal(context, toolName, verdict)
            return verdict
        }
        return ALLOW
    }

    /** Result to return instead of running the tool, or null to proceed. */
    fun enforce(toolName: String, subject: String, args: OffloadArgs): NativeOffloadResult? {
        val context = appContext ?: return null
        val verdict = inspect(context, toolName, subject)
        if (verdict.decision == Decision.ALLOW) return null
        if (verdict.decision == Decision.WARN) {
            // Warning does not block: it is recorded and the action proceeds.
            // Strict mode turns warnings into denials before we get here.
            return null
        }
        val body = JSONObject()
            .put("error", "reflex_blocked")
            .put("rule", verdict.ruleId)
            .put("message", verdict.reason)
            .put("note", "the action was stopped before it ran; the reason is in the reflex journal")
        return NativeOffloadResult(127, OffloadOutput.formatBody(body.toString(), args) + "\n")
    }

    private fun parseCustom(context: Context): List<Rule> =
        customRules(context).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val parts = line.split('|').map { it.trim() }
                if (parts.size < 3) return@mapNotNull null
                runCatching {
                    Rule(
                        id = parts[0],
                        decision = runCatching { Decision.valueOf(parts[1].uppercase()) }
                            .getOrDefault(Decision.WARN),
                        pattern = Regex(parts[2], RegexOption.IGNORE_CASE),
                        reason = parts.getOrElse(3) { "owner rule" },
                    )
                }.getOrNull()
            }
            .toList()

    // ---- journal --------------------------------------------------------

    private fun journalFile(context: Context) = File(context.filesDir, "reflex.log")

    private fun journal(context: Context, toolName: String, verdict: Verdict) {
        runCatching {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            journalFile(context).appendText("$stamp ${verdict.decision} ${verdict.ruleId} $toolName\n")
        }.onFailure { AppLogger.warning(TAG, "journal write failed: ${it.message}") }
    }

    /** The last [limit] journal lines, for a person asking why something stopped. */
    fun tail(context: Context, limit: Int = 20): List<String> {
        val f = journalFile(context)
        if (!f.isFile) return emptyList()
        return f.readLines().takeLast(limit)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}