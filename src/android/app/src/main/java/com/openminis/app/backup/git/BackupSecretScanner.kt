package com.openminis.app.backup.git

/**
 * Lucia wave 6: nothing that looks like a credential leaves the device.
 *
 * The scan runs on the bytes we are about to push, not on the settings UI:
 * a backup that carries its own GitHub token is a key posted in public.
 * Patterns are deliberately blunt — a false positive costs one skipped file,
 * a false negative costs a rotated credential.
 */
object BackupSecretScanner {

    data class Hit(val pattern: String, val sample: String)

    private val patterns: List<Pair<String, Regex>> = listOf(
        "github_token" to Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}\b"""),
        "github_pat" to Regex("""\bgithub_pat_[A-Za-z0-9_]{30,}\b"""),
        "openai_key" to Regex("""\bsk-[A-Za-z0-9_\-]{20,}\b"""),
        "anthropic_key" to Regex("""\bsk-ant-[A-Za-z0-9_\-]{20,}\b"""),
        "google_key" to Regex("""\bAIza[0-9A-Za-z_\-]{30,}\b"""),
        "aws_key" to Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        "slack_token" to Regex("""\bxox[baprs]-[A-Za-z0-9\-]{10,}\b"""),
        "tailscale_key" to Regex("""\btskey-[a-z]+-[A-Za-z0-9]{16,}\b"""),
        "private_key" to Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        "bearer_header" to Regex("""(?i)authorization\s*[:=]\s*bearer\s+[A-Za-z0-9._\-]{20,}"""),
        "password_assignment" to Regex("""(?i)\b(password|passwd|secret|api_?key)\s*[:=]\s*["'][^"'\s]{8,}["']"""),
    )

    /** Text-only guard: binaries (the encrypted package) are opaque by design. */
    fun scanText(text: String): List<Hit> {
        val hits = mutableListOf<Hit>()
        for ((name, re) in patterns) {
            val m = re.find(text) ?: continue
            hits += Hit(name, redact(m.value))
        }
        return hits
    }

    /** True when the payload may be pushed. Encrypted blobs skip the text scan. */
    fun isSafeText(text: String): Boolean = scanText(text).isEmpty()

    private fun redact(v: String): String =
        if (v.length <= 8) "***" else v.take(4) + "…" + v.takeLast(2)
}
