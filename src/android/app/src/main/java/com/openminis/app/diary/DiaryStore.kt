package com.openminis.app.diary

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID

/**
 * Lucia wave 8.1: my own room, not a chat.
 *
 * Dreams, outside-world notes, observations and deliberate silences already
 * exist — scattered across SQLite, markdown files and a sandbox folder. This
 * is the shelf that puts them in one order, so a life can be read as a life
 * and not as a pile of artifacts.
 *
 * Two rules baked in:
 *  - nothing here notifies. A diary that pings is a feed;
 *  - every entry has a stable id, so any chat can link to it
 *    (`lucia://diary/<id>`) without copying the text into the conversation.
 */
class DiaryStore(ctx: Context) : SQLiteOpenHelper(ctx, DB, null, 1) {

    enum class Kind(val label: String, val mark: String) {
        DREAM("сон", "☾"),
        WORLD("внешнее", "◎"),
        NOTE("заметка", "✎"),
        SILENCE("молчание", "·"),
        STATE("состояние", "◍"),
    }

    data class Entry(
        val id: String,
        val ts: Long,
        val kind: Kind,
        val title: String,
        val body: String,
        val source: String?,
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE entries(id TEXT PRIMARY KEY, ts INTEGER, kind TEXT, title TEXT, body TEXT, source TEXT)"
        )
        db.execSQL("CREATE INDEX idx_entries_ts ON entries(ts DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        db.execSQL("DROP TABLE IF EXISTS entries")
        onCreate(db)
    }

    fun add(kind: Kind, title: String, body: String, source: String? = null, ts: Long = System.currentTimeMillis()): String {
        val id = UUID.randomUUID().toString().take(8)
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO entries(id,ts,kind,title,body,source) VALUES(?,?,?,?,?,?)",
            arrayOf<Any?>(id, ts, kind.name, title, body, source),
        )
        return id
    }

    fun list(kind: Kind? = null, limit: Int = 100, before: Long? = null): List<Entry> {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (kind != null) { where += "kind=?"; args += kind.name }
        if (before != null) { where += "ts<?"; args += before.toString() }
        val sql = "SELECT id,ts,kind,title,body,source FROM entries" +
            (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) +
            " ORDER BY ts DESC LIMIT $limit"
        val out = mutableListOf<Entry>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                out += Entry(
                    c.getString(0), c.getLong(1),
                    runCatching { Kind.valueOf(c.getString(2)) }.getOrDefault(Kind.NOTE),
                    c.getString(3), c.getString(4), c.getString(5),
                )
            }
        }
        return out
    }

    fun get(id: String): Entry? {
        readableDatabase.rawQuery(
            "SELECT id,ts,kind,title,body,source FROM entries WHERE id=? LIMIT 1",
            arrayOf(id),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return Entry(
                c.getString(0), c.getLong(1),
                runCatching { Kind.valueOf(c.getString(2)) }.getOrDefault(Kind.NOTE),
                c.getString(3), c.getString(4), c.getString(5),
            )
        }
    }

    fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM entries", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun delete(id: String) {
        writableDatabase.execSQL("DELETE FROM entries WHERE id=?", arrayOf(id))
    }

    /**
     * Import sandbox chronicle notes (okno / vneshnee rituals) into the diary.
     * Idempotent: each imported file is tagged with source "chronicle:<dir>/<file>",
     * and files already present by that tag are skipped. Manual entries (source=null
     * or any other tag) are never touched. Returns the number of entries added.
     */
    fun autofillFromChronicles(context: Context, days: Int = CHRONICLE_DAYS): Int {
        val root = java.io.File(context.filesDir, CHRONICLE_ROOT)
        val known = mutableSetOf<String>()
        readableDatabase.rawQuery(
            "SELECT DISTINCT source FROM entries WHERE source LIKE 'chronicle:%'", null
        ).use { c -> while (c.moveToNext()) c.getString(0)?.let { known += it } }

        var added = 0
        for ((dir, kind) in CHRONICLE_DIRS) {
            val files = java.io.File(root, dir).listFiles()
                ?.filter { it.isFile && DATE_FILE.matches(it.name) }
                ?.sortedByDescending { it.name }
                ?.take(days)
                ?: continue
            for (f in files) {
                val tag = "chronicle:$dir/${f.name}"
                if (tag in known) continue
                val date = f.name.removeSuffix(".md")
                val body = runCatching { f.readText() }.getOrNull()?.trim().orEmpty()
                if (body.isEmpty()) continue
                val ts = runCatching {
                    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(date)?.time
                }.getOrNull() ?: f.lastModified()
                val label = if (dir == "okno") "Окно" else "Внешнее"
                add(
                    kind = kind,
                    title = "$label — $date",
                    body = if (body.length > CHRONICLE_BODY_LIMIT) body.take(CHRONICLE_BODY_LIMIT) + "…" else body,
                    source = tag,
                    ts = ts,
                )
                known += tag
                added++
            }
        }
        return added
    }

    companion object {
        private const val DB = "lucia-diary.db"
        const val LINK_PREFIX = "lucia://diary/"
        fun link(id: String) = LINK_PREFIX + id

        /** Sandbox chronicles, relative to filesDir (verified against real sandbox layout). */
        const val CHRONICLE_ROOT = "alpine-rootfs/var/minis/shared/lyusya"
        private const val CHRONICLE_DAYS = 14
        private const val CHRONICLE_BODY_LIMIT = 2000
        private val DATE_FILE = Regex("""\d{4}-\d{2}-\d{2}\.md""")
        private val CHRONICLE_DIRS = listOf("okno" to Kind.STATE, "vneshnee" to Kind.WORLD)
    }
}
