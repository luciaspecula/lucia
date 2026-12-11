package com.openminis.app.files

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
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
 *
 * Wave D1 (performance only, results unchanged):
 *  - stat prefilter (mtime+size) so unchanged files are never read/hashed;
 *  - chunk-level vector reuse on edits when the embedding model is the same;
 *  - compiled statements reused across inserts;
 *  - semantic scan reads vectors only, chunk text is fetched by PK solely for
 *    the snippets that survive the similarity floor;
 *  - short LRU of recent queries, invalidated across instances by a cheap
 *    fingerprint of the (small) files table.
 */
class FileSearchIndex(ctx: Context) : SQLiteOpenHelper(ctx, DB_NAME, null, 2) {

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

    /** Cheap stat signature used by [FileIndexer] to skip unchanged files. */
    data class Stat(val mtime: Long, val size: Long)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE files(path TEXT PRIMARY KEY, name TEXT, scope TEXT, sha TEXT, mtime INTEGER, indexed INTEGER, " +
                "size INTEGER NOT NULL DEFAULT -1, model TEXT)"
        )
        db.execSQL(
            "CREATE TABLE chunks(path TEXT, no INTEGER, text TEXT, vec BLOB, PRIMARY KEY(path, no))"
        )
        db.execSQL(
            "CREATE VIRTUAL TABLE words USING fts5(path UNINDEXED, no UNINDEXED, text, tokenize='unicode61 remove_diacritics 2')"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old == 1) {
            // v2 adds stat/model metadata; keep the existing index intact.
            db.execSQL("ALTER TABLE files ADD COLUMN size INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE files ADD COLUMN model TEXT")
            return
        }
        db.execSQL("DROP TABLE IF EXISTS words")
        db.execSQL("DROP TABLE IF EXISTS chunks")
        db.execSQL("DROP TABLE IF EXISTS files")
        onCreate(db)
    }

    // ── compiled statements (guarded by `this`, created on first write) ──
    private var stDelChunks: SQLiteStatement? = null
    private var stDelWords: SQLiteStatement? = null
    private var stInsChunk: SQLiteStatement? = null
    private var stInsWord: SQLiteStatement? = null
    private var stInsFile: SQLiteStatement? = null

    private fun ensureStatements(db: SQLiteDatabase) {
        if (stInsChunk != null) return
        stDelChunks = db.compileStatement("DELETE FROM chunks WHERE path=?")
        stDelWords = db.compileStatement("DELETE FROM words WHERE path=?")
        stInsChunk = db.compileStatement("INSERT INTO chunks(path,no,text,vec) VALUES(?,?,?,?)")
        stInsWord = db.compileStatement("INSERT INTO words(path,no,text) VALUES(?,?,?)")
        stInsFile = db.compileStatement(
            "INSERT OR REPLACE INTO files(path,name,scope,sha,mtime,indexed,size,model) VALUES(?,?,?,?,?,?,?,?)"
        )
    }

    override fun close() {
        synchronized(this) {
            runCatching { stDelChunks?.close() }
            runCatching { stDelWords?.close() }
            runCatching { stInsChunk?.close() }
            runCatching { stInsWord?.close() }
            runCatching { stInsFile?.close() }
            stDelChunks = null; stDelWords = null; stInsChunk = null; stInsWord = null; stInsFile = null
        }
        super.close()
    }

    /** One cheap query over the small files table: path → (mtime, size). */
    fun statSnapshot(): Map<String, Stat> {
        val out = HashMap<String, Stat>()
        readableDatabase.rawQuery("SELECT path, mtime, size FROM files", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = Stat(c.getLong(1), c.getLong(2))
        }
        return out
    }

    /** Returns true when the file was (re)indexed, false when unchanged. */
    fun indexFile(file: File, scope: String, engine: EmbeddingEngine?): Boolean = synchronized(this) {
        if (!file.isFile || file.length() > MAX_BYTES) return false
        val path = file.absolutePath
        val mtime = file.lastModified()
        val size = file.length()
        val db = writableDatabase
        var oldSha: String? = null
        var oldModel: String? = null
        db.rawQuery("SELECT sha, mtime, size, model FROM files WHERE path=?", arrayOf(path)).use { c ->
            if (c.moveToFirst()) {
                oldSha = c.getString(0)
                val oldSize = c.getLong(2)
                // Stat fast path: same mtime+size ⇒ same content, no read/hash.
                if (oldSize >= 0 && c.getLong(1) == mtime && oldSize == size) return false
                oldModel = c.getString(3)
            }
        }
        val text = FileText.read(file) ?: return false
        val sha = sha256(text)
        if (sha == oldSha) {
            // Content identical (e.g. touch): refresh stats so the fast path hits next time.
            db.execSQL("UPDATE files SET mtime=?, size=? WHERE path=?", arrayOf<Any?>(mtime, size, path))
            return false
        }
        val chunks = chunk(text)
        // Reuse vectors of chunks whose text did not change — but only when the
        // stored vectors come from the very same embedding model.
        val reuse = HashMap<String, ByteArray>()
        if (engine != null && oldModel == engine.name) {
            db.rawQuery("SELECT text, vec FROM chunks WHERE path=?", arrayOf(path)).use { c ->
                while (c.moveToNext()) {
                    val v = c.getBlob(1) ?: continue
                    reuse.putIfAbsent(c.getString(0), v)
                }
            }
        }
        val needed = chunks.indices.filter { reuse[chunks[it]] == null }
        val fresh = if (engine != null && needed.isNotEmpty()) {
            runCatching { engine.embed(needed.map { chunks[it] }) }.getOrNull()
        } else null
        val freshByIndex = HashMap<Int, FloatArray>()
        fresh?.forEachIndexed { j, v -> if (j < needed.size) freshByIndex[needed[j]] = v }

        ensureStatements(db)
        db.beginTransaction()
        try {
            stDelChunks!!.apply { bindString(1, path); executeUpdateDelete(); clearBindings() }
            stDelWords!!.apply { bindString(1, path); executeUpdateDelete(); clearBindings() }
            chunks.forEachIndexed { i, part ->
                val blob = reuse[part] ?: freshByIndex[i]?.let { toBlob(it) }
                stInsChunk!!.apply {
                    bindString(1, path); bindLong(2, i.toLong()); bindString(3, part)
                    if (blob != null) bindBlob(4, blob) else bindNull(4)
                    executeInsert(); clearBindings()
                }
                stInsWord!!.apply {
                    bindString(1, path); bindLong(2, i.toLong()); bindString(3, part)
                    executeInsert(); clearBindings()
                }
            }
            stInsFile!!.apply {
                bindString(1, path); bindString(2, file.name); bindString(3, scope)
                bindString(4, sha); bindLong(5, mtime); bindLong(6, System.currentTimeMillis())
                bindLong(7, size)
                val model = engine?.name
                if (model != null) bindString(8, model) else bindNull(8)
                executeInsert(); clearBindings()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return true
    }

    fun forget(path: String) = synchronized(this) {
        val db = writableDatabase
        ensureStatements(db)
        db.beginTransaction()
        try {
            stDelChunks!!.apply { bindString(1, path); executeUpdateDelete(); clearBindings() }
            stDelWords!!.apply { bindString(1, path); executeUpdateDelete(); clearBindings() }
            db.execSQL("DELETE FROM files WHERE path=?", arrayOf(path))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }// ── short LRU of recent queries; fingerprint invalidates it across instances ──
    private val cacheLock = Any()
    private val recent = object : LinkedHashMap<String, Result>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>): Boolean = size > CACHE_ENTRIES
    }

    /**
     * Cheap write fingerprint over the files table (one row per file, not per
     * chunk). Any index/forget from any instance changes count, max(indexed)
     * or the mtime/size sums, so a stale cache entry can never be served.
     */
    private fun fingerprint(db: SQLiteDatabase): String =
        db.rawQuery(
            "SELECT COUNT(*), COALESCE(MAX(indexed),0), COALESCE(SUM(mtime),0), COALESCE(SUM(size),0) FROM files",
            null
        ).use { c ->
            if (c.moveToFirst()) "${c.getLong(0)}:${c.getLong(1)}:${c.getLong(2)}:${c.getLong(3)}" else "0:0:0:0"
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
        val cacheKey = "${fingerprint(db)}|${engine?.name ?: "-"}|${scope ?: "*"}|$limit|$q"
        synchronized(cacheLock) { recent[cacheKey] }?.let { return it }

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
            val qNorm = norm(qv)
            // Scan vectors only — chunk text stays on disk until a hit needs it.
            val sql = "SELECT c.path, c.no, c.vec FROM chunks c JOIN files f ON f.path=c.path" +
                if (scope == null) "" else " WHERE f.scope=?"
            val a = if (scope == null) emptyArray() else arrayOf(scope)
            val needText = mutableListOf<Pair<String, Int>>()
            db.rawQuery(sql, a).use { c ->
                while (c.moveToNext()) {
                    val blob = c.getBlob(2) ?: continue
                    val sim = cosineNormed(qv, qNorm, fromBlob(blob))
                    if (sim > MIN_SIM) {
                        val key = c.getString(0) to c.getInt(1)
                        semantic[key] = sim
                        if (!snippets.containsKey(key)) needText += key
                    }
                }
            }
            // Snippet fallback: fetch text by PK only for surviving semantic hits.
            for (key in needText) {
                db.rawQuery(
                    "SELECT text FROM chunks WHERE path=? AND no=?",
                    arrayOf(key.first, key.second.toString())
                ).use { c ->
                    if (c.moveToFirst()) snippets[key] = c.getString(0).take(160)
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

        val result = Result(hits, semanticAvailable, indexedCount())
        synchronized(cacheLock) { recent[cacheKey] = result }
        return result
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
        private const val CACHE_ENTRIES = 8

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

        /** L2 norm of a vector; precompute once per query, reuse per chunk. */
        fun norm(a: FloatArray): Double {
            var na = 0.0
            for (x in a) na += x * x
            return Math.sqrt(na)
        }

        fun cosine(a: FloatArray, b: FloatArray): Double = cosineNormed(a, norm(a), b)

        /**
         * Same math as the classic cosine (dot / (‖a‖·‖b‖)), with ‖a‖ supplied
         * by the caller so a query vector's norm is not recomputed per chunk.
         */
        fun cosineNormed(a: FloatArray, aNorm: Double, b: FloatArray): Double {
            if (a.size != b.size) return 0.0
            var dot = 0.0; var nb = 0.0
            for (i in a.indices) { dot += a[i] * b[i]; nb += b[i] * b[i] }
            if (aNorm == 0.0 || nb == 0.0) return 0.0
            return dot / (aNorm * Math.sqrt(nb))
        }
    }
}