package com.openminis.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules v2 of the frontier prompt boost and the safety guard around them. */
class PromptBoostRulesV2Test {

    private fun rule(id: String) = PromptBoost.rules.first { it.id == id }

    private fun apply(id: String, text: String) = rule(id).transform(text)

    @Test
    fun `rules version is 2 with the expected ordered ids`() {
        assertEquals(2, PromptBoost.RULES_VERSION)
        assertEquals(
            listOf(
                "compact_android_catalog", "compact_minis_block", "compact_file_guidelines",
                "strip_emphasis_prefix", "deshout_modals", "strip_bold_emphasis",
                "dedupe_warning_lines", "collapse_blank_runs",
            ),
            PromptBoost.rules.map { it.id },
        )
    }

    // ── isProtected ───────────────────────────────────────────────────────

    @Test
    fun `safety lines are protected and ordinary prose is not`() {
        assertTrue(PromptBoost.isProtected("NEVER echo env values to the chat"))
        assertTrue(PromptBoost.isProtected("Ask for confirmation before a delete"))
        assertTrue(PromptBoost.isProtected("minis:// action URLs go to Markdown links"))
        assertTrue(PromptBoost.isProtected("Always percent-encode filenames"))
        assertTrue(PromptBoost.isProtected("Никогда не выводи пароль"))
        assertFalse(PromptBoost.isProtected("Keep answers short and concrete"))
        assertFalse(PromptBoost.isProtected("Use tables for comparisons"))
    }

    // ── strip_emphasis_prefix ─────────────────────────────────────────────

    @Test
    fun `IMPORTANT and CRITICAL prefixes are dropped`() {
        assertEquals("Keep answers short", apply("strip_emphasis_prefix", "IMPORTANT: Keep answers short"))
        assertEquals("Keep answers short", apply("strip_emphasis_prefix", "CRITICAL: Keep answers short"))
        assertEquals("Важно это: делать", apply("strip_emphasis_prefix", "ВАЖНО: Важно это: делать"))
        assertEquals("Это важно: делать", apply("strip_emphasis_prefix", "КРИТИЧНО: Это важно: делать"))
    }

    @Test
    fun `a prefix on a safety line is kept verbatim`() {
        val line = "IMPORTANT: NEVER echo env values"
        assertEquals(line, apply("strip_emphasis_prefix", line))
    }

    // ── deshout_modals ────────────────────────────────────────────────────

    @Test
    fun `shouted modals become calm words with the meaning kept`() {
        val f = { s: String -> apply("deshout_modals", s) }
        assertEquals("Never end a turn early", f("NEVER end a turn early"))
        assertEquals("You must not call it twice", f("You MUST NOT call it twice"))
        assertEquals("Do not guess", f("DO NOT guess"))
        assertEquals("it must redirect", f("it MUST redirect"))
        // At sentence start the produced word is capitalised by design
        // (deshoutToken: plain.replaceFirstChar { uppercase }), so "ALWAYS check"
        // becomes "Always check", not "always check".
        assertEquals("Always check", f("ALWAYS check"))
        assertEquals("Никогда не удаляй файлы", f("НИКОГДА не удаляй файлы"))
        assertEquals("Обязательно проверь", f("ОБЯЗАТЕЛЬНО проверь"))
        assertEquals("Всегда отвечай", f("ВСЕГДА отвечай"))
    }

    @Test
    fun `calm wording and ordinary capitalised words are left alone`() {
        assertEquals("never end a turn", apply("deshout_modals", "never end a turn"))
        assertEquals("Use the TODO list", apply("deshout_modals", "Use the TODO list"))
        assertEquals("NEVERLY is not a modal", apply("deshout_modals", "NEVERLY is not a modal"))
    }

    @Test
    fun `shouting on a safety line is not rewritten`() {
        val line = "NEVER echo the API key"
        assertEquals(line, apply("deshout_modals", line))
    }

    // ── strip_bold_emphasis ───────────────────────────────────────────────

    @Test
    fun `bold markers are removed and the text kept`() {
        assertEquals("Short answers only", apply("strip_bold_emphasis", "**Short answers** only"))
        assertEquals("a b", apply("strip_bold_emphasis", "**a** **b**"))
        assertEquals("2 * 3 = 6", apply("strip_bold_emphasis", "2 * 3 = 6"))
    }

    @Test
    fun `bold on a safety line is kept`() {
        val line = "**Never** echo a secret"
        assertEquals(line, apply("strip_bold_emphasis", line))
    }

    // ── dedupe_warning_lines ──────────────────────────────────────────────

    @Test
    fun `an exact duplicate long line is dropped, short repeats stay`() {
        val long = "This is a long warning line that is repeated on purpose here."
        val text = "$long\nmiddle\n$long"
        assertEquals("$long\nmiddle", apply("dedupe_warning_lines", text))

        val short = "- item"
        assertEquals("$short\n$short", apply("dedupe_warning_lines", "$short\n$short"))
    }

    @Test
    fun `near-duplicates that differ in wording are both kept`() {
        val a = "Alpha line that is long enough to be considered a warning."
        val b = "Alpha line that is long enough to be considered a warning!!"
        assertEquals("$a\n$b", apply("dedupe_warning_lines", "$a\n$b"))
    }

    @Test
    fun `a duplicated safety rule is kept exactly once`() {
        val line = "NEVER echo env values; confirmation is required for deletes."
        assertEquals(line, apply("dedupe_warning_lines", "$line\n$line"))
    }

    // ── collapse_blank_runs ───────────────────────────────────────────────

    @Test
    fun `three or more newlines collapse to one blank line`() {
        assertEquals("a\n\nb", apply("collapse_blank_runs", "a\n\n\n\n\nb"))
        assertEquals("a\n\nb", apply("collapse_blank_runs", "a\n\n\nb"))
        assertEquals("a\n\nb", apply("collapse_blank_runs", "a\n\nb"))
        assertEquals("a\nb", apply("collapse_blank_runs", "a\nb"))
    }

    // ── section compaction (v2) ───────────────────────────────────────────

    @Test
    fun `the android CLI catalog is compacted and keeps the key boundaries`() {
        val text = "before\nAndroid framework commands:\n" + "lots of catalog prose ".repeat(40) +
            "\nInteractive terminal: minis://open_terminal\nafter"
        val out = apply("compact_android_catalog", text)
        assertFalse(out.contains("lots of catalog prose"))
        assertTrue(out.startsWith("before\n"))
        assertTrue(out.contains("Interactive terminal: minis://open_terminal"))
        assertTrue(out.trimEnd().endsWith("after"))
        assertTrue(out.contains("permission_denied"))
        assertTrue(out.contains("minis-scheduled"))
    }

    @Test
    fun `sections without the markers are untouched`() {
        val text = "Just some ordinary text\nwith no catalog markers"
        assertEquals(text, apply("compact_android_catalog", text))
        assertEquals(text, apply("compact_minis_block", text))
        assertEquals(text, apply("compact_file_guidelines", text))
    }

    // ── boost as a whole ──────────────────────────────────────────────────

    @Test
    fun `boost is deterministic and reports only the rules that changed something`() {
        val base = "IMPORTANT: Be brief.\n\n\n\nNext."
        assertEquals(PromptBoost.boost(base), PromptBoost.boost(base))
        assertEquals(listOf("strip_emphasis_prefix", "collapse_blank_runs"), PromptBoost.appliedRuleIds(base))
        assertEquals("Be brief.\n\nNext.", PromptBoost.boost(base))
        assertEquals(emptyList<String>(), PromptBoost.appliedRuleIds("plain text"))
    }

    @Test
    fun `boost leaves secrets and minis boundaries intact`() {
        val secret = "NEVER echo the API key; secret=sk-abcdefghijklmnop1234"
        val minis = "minis:// action URLs are not web URLs: percent-encode them"
        val out = PromptBoost.boost("IMPORTANT: be calm\n$secret\n$minis\n**bold prose**")
        assertTrue(out.contains(secret))
        assertTrue(out.contains(minis))
        assertEquals("be calm\n$secret\n$minis\nbold prose", out)
    }

    @Test
    fun `base hash is a stable sha-256`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            PromptBoost.baseHash(""),
        )
        assertEquals(PromptBoost.baseHash("abc"), PromptBoost.baseHash("abc"))
        assertNotEquals(PromptBoost.baseHash("abc"), PromptBoost.baseHash("abd"))
    }

    @Test
    fun `mode strings are normalised`() {
        assertEquals(PromptBoost.MODE_BOOST, PromptBoost.normalizeMode(" Boost "))
        assertEquals(PromptBoost.MODE_BOOST, PromptBoost.normalizeMode("boost"))
        assertEquals(PromptBoost.MODE_NORMAL, PromptBoost.normalizeMode("normal"))
        assertEquals(PromptBoost.MODE_NORMAL, PromptBoost.normalizeMode("b00st"))
        assertEquals(PromptBoost.MODE_NORMAL, PromptBoost.normalizeMode(null))
    }
}
