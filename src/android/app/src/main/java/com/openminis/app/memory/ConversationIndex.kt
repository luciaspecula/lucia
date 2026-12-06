package com.openminis.app.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openminis.app.embed.EmbeddingEngine
import com.openminis.app.files.FileSearchIndex
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Index of past turns: one row per window of a message, with its vector.
 * Reuses the same cosine/blob helpers as the file index — one mechanism,
 * two corpora, no second math to keep correct.
 */
class ConversationIndex(ctx: Context) : SQLiteOpenHelper(ctx, "lucia-conv-memory.db", null, 1) {

    data class Frag(val sessionId: String, val messageId: String, val ts: Long, val role: String, val text: String)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE frags(session TEXT, msg TEXT, no INTEGER, ts INTEGER, role TEXT, text TEXT, vec BLOB, " +
                "PRIMARY KEY(msg, no))"
        )
        db.execSQL("CREATE INDEX idx_frags_ts ON frags(ts DESC)")
        db.execSQL("CREATE INDEX idx_frags_session ON frags(session)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        db.execSQL("DROP TABLE IF EXISTS frags"); onCreate(db)
    }

    /** Returns false when this message was already indexed. */
    fun index(sessionId: String, messageId: String, ts: Long, role: String, text: String, engine: EmbeddingEngine?): Boolean {
        if (text.isBlank() || engine == null) return false
        val db = writableDatabase
        db.rawQuery("SELECT 1 FROM frags WHERE msg=? LIMIT 1", arrayOf(messageId)).use {
            if (it.moveToFirst()) return false
        }
        val parts = chunk(text)
        if (parts.isEmpty()) return false
        val vecs = runCatching { engine.embed(parts) }.getOrNull() ?: return false
        db.beginTransaction()
        try {
            parts.forEachIndexed { i, p ->
                db.execSQL(
                    "INSERT OR REPLACE INTO frags(session,msg,no,ts,role,text,vec) VALUES(?,?,?,?,?,?,?)",
                    arrayOf<Any?>(sessionId, messageId, i, ts, role, p, toBlob(vecs[i]))
                )
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return true
    }

    fun search(query: String, engine: EmbeddingEngine?, s: MemorySettings, sessionId: String?): List<Pair<Frag, Double>> {
        if (engine == null) return emptyList()
        val qv = runCatching { engine.embed(listOf(query)).first() }.getOrNull() ?: return emptyList()
        val now = System.currentTimeMillis()
        val cutoff = if (s.maxAgeDays > 0) now - s.maxAgeDays * 86_400_000L else 0L
        val sql = StringBuilder("SELECT session,msg,ts,role,text,vec FROM frags WHERE ts>=?")
        val args = mutableListOf(cutoff.toString())
        if (s.currentChatOnly && sessionId != null) { sql.append(" AND session=?"); args += sessionId }
        sql.append(" ORDER BY ts DESC LIMIT 6000")
        val out = mutableListOf<Pair<Frag, Double>>()
        readableDatabase.rawQuery(sql.toString(), args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val blob = c.getBlob(5) ?: continue
                val sim = FileSearchIndex.cosine(qv, fromBlob(blob))
                if (sim < s.minSimilarity) continue
                val ts = c.getLong(2)
                val ageDays = ((now - ts) / 86_400_000.0).coerceAtLeast(0.0)
                val recency = 1.0 / (1.0 + ageDays / 7.0)
                val score = (1 - s.recencyWeight) * sim + s.recencyWeight * recency
                out += Frag(c.getString(0), c.getString(1), ts, c.getString(3), c.getString(4)) to score
            }
        }
        return out.sortedByDescending { it.second }.take(s.topK)
    }

    /** Renders the recall block, trimmed to the character budget. */
    fun render(hits: List<Pair<Frag, Double>>, maxChars: Int): String {
        if (hits.isEmpty()) return ""
        val sb = StringBuilder("<memory>\n")
        for ((f, score) in hits) {
            val head = "- [${java.text.SimpleDateFormat("dd.MM.yy", java.util.Locale.US).format(java.util.Date(f.ts))}] "
            val line = head + f.text.replace("\n", " ").take(600) + "\n"
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        sb.append("</memory>")
        return sb.toString()
    }

    fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM frags", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun forgetSession(sessionId: String) {
        writableDatabase.execSQL("DELETE FROM frags WHERE session=?", arrayOf(sessionId))
    }

    fun clear() { writableDatabase.execSQL("DELETE FROM frags") }

    private fun chunk(text: String): List<String> {
        val w = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (w.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var i = 0
        while (i < w.size && out.size < 12) {
            val end = minOf(i + 180, w.size)
            out += w.subList(i, end).joinToString(" ")
            i += 140
        }
        return out
    }

    private fun toBlob(v: FloatArray): ByteArray {
        val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putFloat(it) }; return b.array()
    }

    private fun fromBlob(bytes: ByteArray): FloatArray {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { b.getFloat(it * 4) }
    }
}
