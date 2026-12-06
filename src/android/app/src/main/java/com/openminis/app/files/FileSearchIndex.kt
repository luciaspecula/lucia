package com.openminis.app.files

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openminis.app.embed.EmbeddingEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Lucia wave 7: three ways to find a file, in one index.
 *
 * Names are free, words are cheap, meaning needs a model. The index keeps all
 * three side by side so the caller can merge them instead of choosing: word
 * search wins on identifiers and codes, embeddings win on paraphrase.
 *
 * Everything lives in one SQLite file next to the app database: an FTS5 table
 * for words and a plain table holding chunk text + vector blob. Cosine runs
 * over the vectors in memory — for tens of thousands of chunks that is a few
 * milliseconds and no extra dependency.
 */
class FileSearchIndex(ctx: Context) : SQLiteOpenHelper(ctx, DB_NAME, null, 1) {

    data class Hit(
        val path: String,
        val name: String,
        val chunk: Int,
        val snippet: String,
        val wordScore: Double,
        val semanticScore: Double,
        val score: Double,
        val by: String,
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE files(path TEXT PRIMARY KEY, name TEXT, scope TEXT, sha TEXT, mtime INTEGER, indexed INTEGER)"
        )
        db.execSQL(
            "CREATE TABLE chunks(path TEXT, no INTEGER, text TEXT, vec BLOB, PRIMARY KEY(path, no))"
        )
        db.execSQL(
            "CREATE VIRTUAL TABLE words USING fts5(path UNINDEXED, no UNINDEXED, text, tokenize='unicode61 remove_diacritics 2')"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        db.execSQL("DROP TABLE IF EXISTS words")
        db.execSQL("DROP TABLE IF EXISTS chunks")
        db.execSQL("DROP TABLE IF EXISTS files")
        onCreate(db)
    }

    /** Returns true when the file was (re)indexed, false when unchanged. */
    fun indexFile(file: File, scope: String, engine: EmbeddingEngine?): Boolean {
        if (!file.isFile || file.length() > MAX_BYTES) return false
        val text = FileText.read(file) ?: return false
        val sha = sha256(text)
        val db = writableDatabase
        db.rawQuery("SELECT sha FROM files WHERE path=?", arrayOf(file.absolutePath)).use { c ->
            if (c.moveToFirst() && c.getString(0) == sha) return false
        }
        val chunks = chunk(text)
        val vectors = engine?.let { runCatching { it.embed(chunks) }.getOrNull() }
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM chunks WHERE path=?", arrayOf(file.absolutePath))
            db.execSQL("DELETE FROM words WHERE path=?", arrayOf(file.absolutePath))
            chunks.forEachIndexed { i, part ->
                val vec = vectors?.getOrNull(i)
                db.execSQL(
                    "INSERT INTO chunks(path,no,text,vec) VALUES(?,?,?,?)",
                    arrayOf<Any?>(file.absolutePath, i, part, vec?.let { toBlob(it) })
                )
                db.execSQL(
                    "INSERT INTO words(path,no,text) VALUES(?,?,?)",
                    arrayOf<Any?>(file.absolutePath, i, part)
                )
            }
            db.execSQL(
                "INSERT OR REPLACE INTO files(path,name,scope,sha,mtime,indexed) VALUES(?,?,?,?,?,?)",
                arrayOf<Any?>(file.absolutePath, file.name, scope, sha, file.lastModified(), System.currentTimeMillis())
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return true
    }

    fun forget(path: String) {
        val db = writableDatabase
        db.execSQL("DELETE FROM chunks WHERE path=?", arrayOf(path))
        db.execSQL("DELETE FROM words WHERE path=?", arrayOf(path))
        db.execSQL("DELETE FROM files WHERE path=?", arrayOf(path))
    }

    /**
     * Hybrid search. [scope] null means every chat; otherwise only that chat.
     * When [engine] is null the semantic half is skipped and the result says so
     * through [Result.semanticAvailable] — never a silent downgrade.
     */
    fun search(query: String, scope: String?, engine: EmbeddingEngine?, limit: Int = 30): Result {
        val q = query.trim()
        if (q.isEmpty()) return Result(emptyList(), false, 0)
        val db = readableDatabase
        val words = mutableMapOf<Pair<String, Int>, Double>()
        val snippets = mutableMapOf<Pair<String, Int>, String>()

        val scopeSql = if (scope == null) "" else " AND f.scope = ?"
        val args = mutableListOf(ftsQuery(q))
        if (scope != null) args += scope
        runCatching {
            db.rawQuery(
                "SELECT w.path, w.no, snippet(words, 2, '[', ']', '…', 12), bm25(words) " +
                    "FROM words w JOIN files f ON f.path = w.path " +
                    "WHERE words MATCH ?$scopeSql ORDER BY bm25(words) LIMIT 200",
                args.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(0) to c.getInt(1)
                    words[key] = -c.getDouble(3) // bm25: lower is better
                    snippets[key] = c.getString(2)
                }
            }
        }

        val semantic = mutableMapOf<Pair<String, Int>, Double>()
        var semanticAvailable = false
        val qv = engine?.let { runCatching { it.embed(listOf(q)).first() }.getOrNull() }
        if (qv != null) {
            semanticAvailable = true
            val sql = "SELECT c.path, c.no, c.text, c.vec FROM chunks c JOIN files f ON f.path=c.path" +
                if (scope == null) "" else " WHERE f.scope=?"
            val a = if (scope == null) emptyArray() else arrayOf(scope)
            db.rawQuery(sql, a).use { c ->
                while (c.moveToNext()) {
                    val blob = c.getBlob(3) ?: continue
                    val sim = cosine(qv, fromBlob(blob))
                    if (sim > MIN_SIM) {
                        val key = c.getString(0) to c.getInt(1)
                        semantic[key] = sim
                        snippets.putIfAbsent(key, c.getString(2).take(160))
                    }
                }
            }
        }

        val wMax = words.values.maxOrNull() ?: 1.0
        val keys = words.keys + semantic.keys
        val hits = keys.map { key ->
            val w = (words[key] ?: 0.0) / (if (wMax > 0) wMax else 1.0)
            val s = semantic[key] ?: 0.0
            val nameBoost = if (File(key.first).name.contains(q, ignoreCase = true)) 0.35 else 0.0
            val score = 0.55 * w + 0.45 * s + nameBoost
            Hit(
                path = key.first,
                name = File(key.first).name,
                chunk = key.second,
                snippet = snippets[key].orEmpty(),
                wordScore = w,
                semanticScore = s,
                score = score,
                by = when {
                    w > 0 && s > 0 -> "words+meaning"
                    s > 0 -> "meaning"
                    else -> "words"
                },
            )
        }.sortedByDescending { it.score }.take(limit)

        return Result(hits, semanticAvailable, indexedCount())
    }

    data class Result(val hits: List<Hit>, val semanticAvailable: Boolean, val indexedFiles: Int)

    fun indexedCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM files", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    private fun ftsQuery(q: String): String =
        q.split(Regex("\\s+")).filter { it.isNotBlank() }
            .joinToString(" OR ") { "\"" + it.replace("\"", "") + "\"" }

    private fun chunk(text: String): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var i = 0
        while (i < words.size) {
            val end = minOf(i + CHUNK_WORDS, words.size)
            out += words.subList(i, end).joinToString(" ")
            i += CHUNK_WORDS - CHUNK_OVERLAP
            if (out.size >= MAX_CHUNKS) break
        }
        return out
    }

    companion object {
        private const val DB_NAME = "lucia-file-search.db"
        private const val MAX_BYTES = 2_000_000L
        private const val CHUNK_WORDS = 220
        private const val CHUNK_OVERLAP = 40
        private const val MAX_CHUNKS = 400
        private const val MIN_SIM = 0.25

        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun toBlob(v: FloatArray): ByteArray {
            val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            v.forEach { b.putFloat(it) }
            return b.array()
        }

        fun fromBlob(bytes: ByteArray): FloatArray {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(bytes.size / 4) { b.getFloat(it * 4) }
        }

        fun cosine(a: FloatArray, b: FloatArray): Double {
            if (a.size != b.size) return 0.0
            var dot = 0.0; var na = 0.0; var nb = 0.0
            for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
            if (na == 0.0 || nb == 0.0) return 0.0
            return dot / (Math.sqrt(na) * Math.sqrt(nb))
        }
    }
}
