package com.openminis.app.embed

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

/**
 * Локальное хранилище векторов и поиск по смыслу.
 *
 * Без модели не делает ничего — это только склад и математика.
 * Для наших объёмов (тысячи записей) полный перебор с косинусом быстрее и проще
 * любого индекса: 10 000 × 384 измерения — это доли секунды.
 */
class VectorStore(context: Context, name: String = "embeddings.db") {

    private val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(
        File(context.filesDir, name), null
    ).apply {
        execSQL(
            "CREATE TABLE IF NOT EXISTS vectors(" +
                "id INTEGER PRIMARY KEY, source TEXT, ref TEXT, text TEXT, dim INTEGER, vec BLOB, ts INTEGER)"
        )
        execSQL("CREATE INDEX IF NOT EXISTS idx_vectors_source ON vectors(source)")
        execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_vectors_ref ON vectors(source, ref)")
    }

    fun put(source: String, ref: String, text: String, vec: FloatArray) {
        val buf = java.nio.ByteBuffer.allocate(vec.size * 4)
        vec.forEach { buf.putFloat(it) }
        db.execSQL(
            "INSERT INTO vectors(source, ref, text, dim, vec, ts) VALUES(?,?,?,?,?,?) " +
                "ON CONFLICT(source, ref) DO UPDATE SET text=excluded.text, dim=excluded.dim, vec=excluded.vec, ts=excluded.ts",
            arrayOf(source, ref, text, vec.size, buf.array(), System.currentTimeMillis()),
        )
    }

    fun count(source: String? = null): Int {
        val c = if (source == null) db.rawQuery("SELECT COUNT(*) FROM vectors", null)
        else db.rawQuery("SELECT COUNT(*) FROM vectors WHERE source=?", arrayOf(source))
        c.use { return if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun sources(): JSONArray {
        val arr = JSONArray()
        db.rawQuery("SELECT source, COUNT(*) FROM vectors GROUP BY source", null).use { c ->
            while (c.moveToNext()) arr.put(JSONObject().put("source", c.getString(0)).put("count", c.getInt(1)))
        }
        return arr
    }

    fun search(query: FloatArray, source: String?, limit: Int): JSONArray {
        val qn = norm(query)
        if (qn == 0f) return JSONArray()
        val hits = mutableListOf<Pair<Float, JSONObject>>()
        val sql = if (source == null) "SELECT source, ref, text, dim, vec FROM vectors"
        else "SELECT source, ref, text, dim, vec FROM vectors WHERE source=?"
        val args = if (source == null) null else arrayOf(source)
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val dim = c.getInt(3)
                if (dim != query.size) continue
                val blob = c.getBlob(4)
                val buf = java.nio.ByteBuffer.wrap(blob)
                var dot = 0f
                var vn = 0f
                for (i in 0 until dim) {
                    val v = buf.getFloat(i * 4)
                    dot += v * query[i]
                    vn += v * v
                }
                if (vn == 0f) continue
                val score = dot / (sqrt(vn) * qn)
                hits.add(score to JSONObject()
                    .put("source", c.getString(0))
                    .put("ref", c.getString(1))
                    .put("text", c.getString(2))
                    .put("score", score.toDouble()))
            }
        }
        hits.sortByDescending { it.first }
        val arr = JSONArray()
        hits.take(limit).forEach { arr.put(it.second) }
        return arr
    }

    fun remove(source: String, ref: String?): Int {
        return if (ref == null) db.delete("vectors", "source=?", arrayOf(source))
        else db.delete("vectors", "source=? AND ref=?", arrayOf(source, ref))
    }

    private fun norm(v: FloatArray): Float {
        var s = 0f
        v.forEach { s += it * it }
        return sqrt(s)
    }

    fun close() = db.close()
}
