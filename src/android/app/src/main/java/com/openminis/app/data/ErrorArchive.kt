package com.openminis.app.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Сводный архив ошибок (error archive).
 *
 * One line per record, monthly append-only JSONL files:
 *   filesDir/errors/archive-YYYY-MM.jsonl
 *
 * Record fields: ts (last occurrence, ms), d (logical day yyyy-MM-dd of the
 * dedup group), src (source), sev (severity), sig (normalized signature),
 * msg (masked message <= 2000), det (masked stack trace <= 8000),
 * c (cumulative count for this signature on day d at write time), f (first
 * occurrence, ms).
 *
 * Dedup is per signature per calendar day. [counts] holds the running count;
 * the count is not written on every repeat (a 10 000× loop would otherwise
 * put 10 000 identical lines on disk) but at checkpoints — 1..10, then every
 * 10th up to 100, then every 100th. The reader takes the MAX `c` per
 * (sig, d), so the displayed count is exact at checkpoints and may lag by at
 * most one checkpoint between them.
 *
 * Never throws: every public entry point wraps its work in runCatching and
 * nothing here calls AppLogger (a logging failure must not feed back into
 * the logger).
 */
object ErrorArchive {

    const val DIR_NAME = "errors"
    const val FILE_PREFIX = "archive-"
    const val MAX_MESSAGE = 2000
    const val MAX_DETAIL = 8000
    const val RETAIN_MONTHS = 12

    val SOURCES = listOf("agent", "network", "tts", "scheduled", "db", "ui", "crash", "other")

    private val monthFormat = SimpleDateFormat("yyyy-MM", Locale.US)
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    @Volatile
    private var dir: File? = null

    /** Key "<day>|<signature>" -> running count for this process. */
    private val counts = HashMap<String, Int>()
    private const val MAX_CACHE_ENTRIES = 3000

    /** Single-thread executor so the logger hook never blocks a caller. */
    private val io: java.util.concurrent.ExecutorService? = try {
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "ErrorArchive").apply { isDaemon = true }
        }
    } catch (_: Throwable) {
        null
    }

    @Synchronized
    fun init(context: Context) {
        if (dir != null) return
        runCatching {
            val d = File(context.applicationContext.filesDir, DIR_NAME)
            d.mkdirs()
            dir = d
            io?.execute {
                runCatching { rotate() }
                runCatching { preloadCounts() }
            }
        }
    }

    /** Test / diagnostic hook: drop the cached state so the next init re-runs. */
    @Synchronized
    internal fun resetForTest() {
        dir = null
        counts.clear()
    }

    // ── Public entry points ──────────────────────────────────────────────────

    /** Uncaught exception on any thread. Synchronous: the process may be dying. */
    fun recordCrash(thread: Thread, t: Throwable) {
        runCatching { writeSync("crash", "error", "${t.javaClass.name}: ${t.message.orEmpty()}", stackOf(t)) }
    }

    /** Hook for AppLogger at ERROR level. Asynchronous. */
    fun recordLogged(category: String, message: String) {
        val src = sourceFor(category, message)
        io?.execute { runCatching { writeSync(src, "error", "[$category] $message", "") } }
            ?: runCatching { writeSync(src, "error", "[$category] $message", "") }
    }

    /** Optional explicit hook for modules that want to file a failure themselves. */
    fun record(source: String, severity: String, message: String, detail: String = "") {
        val src = if (source in SOURCES) source else "other"
        io?.execute { runCatching { writeSync(src, severity, message, detail) } }
    }

    // ── Write path ───────────────────────────────────────────────────────────

    @Synchronized
    private fun writeSync(source: String, severity: String, rawMessage: String, rawDetail: String) {
        val d = dir ?: return
        val now = System.currentTimeMillis()
        val msg = mask(rawMessage).take(MAX_MESSAGE)
        val det = mask(rawDetail).take(MAX_DETAIL)
        val sig = signature(msg)
        val day = dayFormat.format(Date(now))
        val key = "$day|$sig"
        val n = (counts[key] ?: 0) + 1
        if (counts.size >= MAX_CACHE_ENTRIES && key !in counts) counts.clear()
        counts[key] = n
        if (!isCheckpoint(n)) return
        val o = JSONObject()
        o.put("ts", now)
        o.put("d", day)
        o.put("src", source)
        o.put("sev", severity)
        o.put("sig", sig)
        o.put("msg", msg)
        o.put("det", det)
        o.put("c", n)
        o.put("f", firstTs(d, key, day, now))
        val line = o.toString()
        // JSONObject escapes \n as \\n, so the record is always a single line.
        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) return
        File(d, FILE_PREFIX + monthFormat.format(Date(now)) + ".jsonl")
            .appendText(line + "\n", Charsets.UTF_8)
    }

    private fun isCheckpoint(n: Int): Boolean =
        n <= 10 || (n <= 100 && n % 10 == 0) || n % 100 == 0

    /**
     * First occurrence of the group. Before the first process restart that is
     * simply `now` of the first event; [preloadCounts] also restores `first`
     * so a group continued from an earlier process keeps its original time.
     */
    private val firsts = HashMap<String, Long>()

    private fun firstTs(d: File, key: String, day: String, now: Long): Long {
        firsts[key]?.let { return it }
        firsts[key] = now
        return now
    }

    /** Restore counts / firstTs for today from the current month's file. */
    private fun preloadCounts() {
        val d = dir ?: return
        val file = File(d, FILE_PREFIX + monthFormat.format(Date()) + ".jsonl")
        if (!file.exists()) return
        val today = dayFormat.format(Date())
        file.useLines { lines ->
            for (line in lines) {
                if (line.isEmpty()) continue
                val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                if (o.optString("d") != today) continue
                val key = today + "|" + o.optString("sig")
                val c = o.optInt("c", 1)
                if (c > (counts[key] ?: 0)) counts[key] = c
                val f = o.optLong("f", 0L)
                if (f > 0L) firsts[key] = f
            }
        }
    }

    /** Delete monthly files older than [RETAIN_MONTHS] months. */
    private fun rotate() {
        val d = dir ?: return
        val cal = Calendar.getInstance()
        cal.add(Calendar.MONTH, -(RETAIN_MONTHS - 1))
        val oldest = monthFormat.format(cal.time)
        d.listFiles { f -> fileNameMonth(f.name) != null }?.forEach { f ->
            val m = fileNameMonth(f.name)
            if (m != null && m < oldest) runCatching { f.delete() }
        }
    }

    private val fileNameRegex = Regex("""^archive-(\d{4}-\d{2})\.jsonl$""")

    private fun fileNameMonth(name: String): String? =
        fileNameRegex.matchEntire(name)?.groupValues?.get(1)

    // ── Read / clear ─────────────────────────────────────────────────────────

    data class Group(
        val signature: String,
        val day: String,
        val source: String,
        val severity: String,
        val message: String,
        val detail: String,
        val count: Int,
        val firstTs: Long,
        val lastTs: Long,
    )

    /**
     * Merged groups, newest first. [sinceMs] filters on lastTs (0 = all),
     * [source] filters on source (null = all). Call off the main thread.
     */
    @Synchronized
    fun load(sinceMs: Long = 0L, source: String? = null): List<Group> {
        val d = dir ?: return emptyList()
        val files = d.listFiles { f -> fileNameMonth(f.name) != null }
            ?.sortedByDescending { it.name } ?: return emptyList()
        val merged = LinkedHashMap<String, Group>()
        for (file in files) {
            runCatching {
                file.forEachLine { line ->
                    if (line.isEmpty()) return@forEachLine
                    val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachLine
                    val src = o.optString("src", "other")
                    if (source != null && src != source) return@forEachLine
                    val sig = o.optString("sig")
                    if (sig.isEmpty()) return@forEachLine
                    val day = o.optString("d")
                    val key = "$day|$sig"
                    val c = o.optInt("c", 1)
                    val f = o.optLong("f", 0L)
                    val ts = o.optLong("ts", 0L)
                    val prev = merged[key]
                    if (prev == null) {
                        merged[key] = Group(
                            signature = sig, day = day, source = src,
                            severity = o.optString("sev", "error"),
                            message = o.optString("msg"), detail = o.optString("det"),
                            count = c, firstTs = if (f > 0) f else ts, lastTs = ts,
                        )
                    } else {
                        merged[key] = prev.copy(
                            count = maxOf(prev.count, c),
                            firstTs = if (f > 0) minOf(prev.firstTs, f) else prev.firstTs,
                            lastTs = maxOf(prev.lastTs, ts),
                            message = if (ts >= prev.lastTs) o.optString("msg") else prev.message,
                            detail = if (ts >= prev.lastTs) o.optString("det") else prev.detail,
                        )
                    }
                }
            }
        }
        return merged.values
            .filter { sinceMs == 0L || it.lastTs >= sinceMs }
            .sortedWith(compareByDescending<Group> { it.lastTs }.thenByDescending { it.firstTs })
    }

    /** Delete every archive file. */
    @Synchronized
    fun clear() {
        runCatching {
            dir?.listFiles { f -> fileNameMonth(f.name) != null }?.forEach { it.delete() }
            counts.clear()
            firsts.clear()
        }
    }

    // ── Classification, masking, signature ───────────────────────────────────

    private val sourceKeywords: List<Pair<String, List<String>>> = listOf(
        "network" to listOf("net", "tailscale", "proxy", "http", "sse", "websocket", "download", "connect"),
        "tts" to listOf("speech", "tts", "voice", "stt", "asr", "recogn"),
        "scheduled" to listOf("schedul", "alarm", "cron", "reminder", "timer"),
        "db" to listOf("db", "room", "repository", "migration", "store", "prefs"),
        "ui" to listOf("ui", "compose", "screen", "render", "webview", "view", "chat", "markdown"),
        "agent" to listOf("agent", "potok", "tool", "shell", "loop", "llm", "provider", "model", "stream", "mcp", "subagent"),
    )

    /** Maps a logger category / message to one of [SOURCES]. */
    fun sourceFor(category: String, message: String): String {
        val hay = "$category $message".take(300).lowercase(Locale.US)
        // Explicit marker wins: "[Net]" prefixes are used across the network module.
        if (hay.contains("[net]")) return "network"
        val cat = category.lowercase(Locale.US)
        for ((src, words) in sourceKeywords) {
            if (words.any { cat.contains(it) }) return src
        }
        for ((src, words) in sourceKeywords) {
            if (words.any { hay.contains("[$src]") || hay.contains("[$src][") }) return src
        }
        return "other"
    }

    /** [PEM-first] Mask PEM blocks before the `key:`-style rule, otherwise the
     *  BEGIN header is eaten first and the private-key body leaks into the archive. */
    private val pemRule = Regex("""-----BEGIN [A-Z ]*-----[\s\S]*?-----END [A-Z ]*-----""")

    private val maskRules: List<Regex> = listOf(
        // Authorization: Bearer xyz / Basic xyz / "Authorization": "xyz"
        Regex("""(?i)(authorization\s*["']?\s*[:=]\s*["']?)(?:bearer|basic|token)?\s*[A-Za-z0-9\-._~+/=]{6,}"""),
        // api_key=…, token: …, secret=…, password=…, key=…
        Regex("""(?i)\b((?:api[-_]?key|access[-_]?token|refresh[-_]?token|auth[-_]?token|token|secret|password|passwd|client[-_]?secret|key)\s*["']?\s*[:=]\s*["']?)[^\s"',;&<>]{4,}"""),
        // Known token shapes
        Regex("""\bsk-[A-Za-z0-9_-]{8,}"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{10,}"""),
        Regex("""\bgithub_pat_[A-Za-z0-9_]{10,}"""),
        Regex("""\bAKIA[0-9A-Z]{12,}\b"""),
        Regex("""(?i)\bbearer\s+[A-Za-z0-9\-._~+/=]{6,}"""),
        Regex("""\bxox[abposr]-[A-Za-z0-9-]{8,}"""),
        // Long hex runs (SHA-256 bodies, raw keys)
        Regex("""\b[0-9a-fA-F]{32,}\b"""),
        // PEM blocks
        pemRule,
    )

    /** Masks credentials in any text before it is stored. */
    fun mask(text: String): String {
        if (text.isEmpty()) return text
        var out = runCatching { pemRule.replace(text, "***") }.getOrDefault(text)
        for ((i, r) in maskRules.withIndex()) {
            if (r === pemRule) continue
            out = runCatching {
                if (i == 0 || i == 1) r.replace(out) { m -> m.groupValues[1] + "***" }
                else r.replace(out, "***")
            }.getOrDefault(out)
        }
        return out
    }

    private val hexRegex = Regex("""\b[0-9a-fA-F]{6,}\b""")
    private val pathRegex = Regex("""(?:/[\w.\-]+){2,}""")
    private val digitsRegex = Regex("""\d+""")
    private val wsRegex = Regex("""\s+""")

    /**
     * Normalized signature: exception type (when the message starts with one)
     * plus the first 120 characters of the message with hex runs, paths and
     * numbers removed.
     */
    fun signature(message: String): String {
        var s = mask(message)
        var type = ""
        val m = Regex("""^([a-zA-Z_][\w$]*(?:\.[a-zA-Z_][\w$]*)+)(?::|Exception\b)""").find(s)
        if (m != null) {
            type = m.groupValues[1].substringAfterLast('.') + ":"
            s = s.substring(m.range.last + 1)
        }
        s = hexRegex.replace(s, "<hex>")
        s = pathRegex.replace(s, "<path>")
        s = digitsRegex.replace(s, "#")
        s = wsRegex.replace(s, " ").trim()
        return type + s.take(120)
    }

    fun stackOf(t: Throwable): String {
        val sb = StringBuilder()
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 5) {
            if (depth > 0) sb.append("Caused by: ")
            sb.append(cur.javaClass.name).append(": ").append(cur.message.orEmpty()).append('\n')
            cur.stackTrace.take(60).forEach { sb.append("    at ").append(it.toString()).append('\n') }
            cur = cur.cause
            depth++
        }
        return sb.toString()
    }
}
