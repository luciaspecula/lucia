package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.embed.Embeddings
import com.openminis.app.files.FileIndexer
import com.openminis.app.files.FileSearchIndex
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * android-filesearch — поиск по файлам чата: имена, слова, смысл.
 *
 *   android-filesearch status
 *   android-filesearch index [--session ID] [--batch N]
 *   android-filesearch find <query> [--session ID] [--all] [--limit N]
 *
 * Без модели поиск честно деградирует до слов и говорит об этом
 * (semantic=false), а не делает вид, что «ничего не найдено».
 */
class FileSearchOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val index by lazy { FileSearchIndex(context) }
    private val embeddings by lazy { Embeddings(context) }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "status"
        val session = args.get("session") ?: request.sessionId

        return try {
            when (sub) {
                "status" -> ok(
                    JSONObject()
                        .put("indexed", index.indexedCount())
                        .put("model", embeddings.status())
                        .put("session", session ?: JSONObject.NULL),
                    args
                )
                "index" -> {
                    // Движок из process-level кэша, освобождение в finally (withEngine).
                    val n = embeddings.withEngine(args.get("model")) { engine ->
                        runBlocking {
                            FileIndexer(context, index).pass(engine, session, args.get("batch")?.toIntOrNull() ?: 40)
                        }
                    }
                    ok(JSONObject().put("indexed_now", n).put("total", index.indexedCount()), args)
                }
                "find" -> {
                    val q = args.positional.drop(1).joinToString(" ").trim()
                    if (q.isEmpty()) return NativeOffloadResult(2, "android-filesearch: find needs a query\n$HELP")
                    val scope = if (args.hasFlag("all")) null else session
                    // Освобождение движка в finally: раньше исключение в search
                    // (напр. SQLiteBlobTooBig) уходило в catch, а сессия ONNX оставалась открытой.
                    val res = embeddings.withEngine(args.get("model")) { engine ->
                        index.search(q, scope, engine, args.get("limit")?.toIntOrNull() ?: 20)
                    }
                    val arr = JSONArray()
                    res.hits.forEach {
                        arr.put(
                            JSONObject()
                                .put("path", it.path).put("name", it.name).put("chunk", it.chunk)
                                .put("snippet", it.snippet).put("score", round(it.score))
                                .put("by", it.by)
                        )
                    }
                    ok(
                        JSONObject().put("query", q).put("scope", scope ?: "all")
                            .put("semantic", res.semanticAvailable)
                            .put("indexed", res.indexedFiles).put("hits", arr),
                        args
                    )
                }
                else -> NativeOffloadResult(2, "android-filesearch: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Exception) {
            NativeOffloadResult(1, JSONObject().put("error", e.message ?: "failed").toString())
        }
    }

    private fun round(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    private fun ok(body: JSONObject, args: OffloadArgs): NativeOffloadResult =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(), args))

    private companion object {
        val HELP = """
            android-filesearch status
            android-filesearch index [--session ID] [--batch N]
            android-filesearch find <query> [--session ID] [--all] [--limit N]
        """.trimIndent()
    }
}
