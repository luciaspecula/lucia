package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.embed.Embeddings
import com.openminis.app.embed.VectorStore
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * android-embed — локальные эмбеддинги и поиск по смыслу.
 *
 *   android-embed status                       есть ли модель, где лежит
 *   android-embed index <source> <ref> <text>  положить текст в индекс
 *   android-embed search <query> [--source S] [--limit N]
 *   android-embed sources                      что проиндексировано
 *   android-embed remove <source> [--ref R]
 *
 * Модель в сборку не входит: кладётся файлом, скачивается отдельно.
 * Пока её нет — честный no_model, векторы не подделываются.
 */
class EmbedOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val embeddings by lazy { Embeddings(context) }
    private val store by lazy { VectorStore(context) }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "status"

        return try {
            when (sub) {
                "status" -> ok(embeddings.status().put("indexed", store.count()).put("sources", store.sources()), args)
                "sources" -> ok(JSONObject().put("sources", store.sources()).put("total", store.count()), args)
                "index" -> {
                    val rest = args.positional.drop(1)
                    if (rest.size < 3) return NativeOffloadResult(2, "android-embed: index needs source, ref, text\n$HELP")
                    embeddings.withEngine(args.get("model")) { engine ->
                        if (engine == null) return@withEngine noModel(args)
                        val text = rest.drop(2).joinToString(" ")
                        val vec = engine.embed(listOf(text)).first()
                        store.put(rest[0], rest[1], text, vec)
                        ok(JSONObject().put("ok", true).put("source", rest[0]).put("ref", rest[1])
                            .put("dim", vec.size).put("model", engine.name), args)
                    }
                }
                "search" -> {
                    val query = args.positional.drop(1).joinToString(" ").trim()
                    if (query.isEmpty()) return NativeOffloadResult(2, "android-embed: search needs a query\n$HELP")
                    embeddings.withEngine(args.get("model")) { engine ->
                        if (engine == null) return@withEngine noModel(args)
                        val vec = engine.embed(listOf(query)).first()
                        val hits = store.search(vec, args.get("source"), (args.get("limit")?.toIntOrNull() ?: 8).coerceIn(1, 100))
                        ok(JSONObject().put("query", query).put("model", engine.name)
                            .put("count", hits.length()).put("results", hits), args)
                    }
                }
                "remove" -> {
                    val source = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "android-embed: remove needs a source\n$HELP")
                    ok(JSONObject().put("removed", store.remove(source, args.get("ref"))), args)
                }
                else -> NativeOffloadResult(2, "android-embed: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun noModel(args: OffloadArgs): NativeOffloadResult =
        NativeOffloadResult(1, OffloadOutput.formatBody(
            JSONObject().put("error", "no_model")
                .put("message", "положи .onnx и tokenizer.json в ${embeddings.dir.absolutePath}; модель в сборку не входит")
                .toString(), args) + "\n")

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private inline fun <T : com.openminis.app.embed.EmbeddingEngine, R> T.use(block: (T) -> R): R =
        try { block(this) } finally { close() }

    private companion object {
        val HELP = """
            android-embed — local embeddings, meaning-based search. No cloud.

              android-embed status | sources
              android-embed index <source> <ref> <text> [--model NAME]
              android-embed search <query> [--source S] [--limit N] [--model NAME]
              android-embed remove <source> [--ref R]

            The model is NOT bundled: drop <name>.onnx and <name>.tokenizer.json
            into the app's embeddings directory. Until then every call returns no_model.
        """.trimIndent()
    }
}
