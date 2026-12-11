package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.embed.Embeddings
import com.openminis.app.memory.ConversationIndex
import com.openminis.app.memory.MemorySettings
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONObject

/**
 * lucia-memory — настройка и проверка семантической памяти разговора.
 *
 *   lucia-memory status
 *   lucia-memory set <key> <value>     enabled|autoIndex|topK|maxChars|minSimilarity|
 *                                      currentChatOnly|recencyWeight|indexAssistant|maxAgeDays|model
 *   lucia-memory recall <query> [--session ID] [--raw]
 *   lucia-memory forget [--session ID | --all]
 *
 * Память включена с умеренным бюджетом (6 фрагментов, 3000 символов).
 * Каждый найденный фрагмент — это токены в промпте; бюджет настраивается.
 */
class MemoryOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val index by lazy { ConversationIndex(context) }
    private val embeddings by lazy { Embeddings(context) }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "status"
        val s = MemorySettings.load(context)

        return try {
            when (sub) {
                "status" -> ok(
                    JSONObject(s.toJson()).put("indexed", index.count()).put("model_available", embeddings.status()),
                    args
                )
                "set" -> {
                    val rest = args.positional.drop(1)
                    if (rest.size < 2) return NativeOffloadResult(2, "lucia-memory: set needs key and value\n$HELP")
                    val key = rest[0]; val v = rest.drop(1).joinToString(" ")
                    val b = v.equals("true", true) || v == "1" || v.equals("on", true)
                    val updated = when (key) {
                        "enabled" -> s.copy(enabled = b)
                        "autoIndex" -> s.copy(autoIndex = b)
                        "currentChatOnly" -> s.copy(currentChatOnly = b)
                        "indexAssistant" -> s.copy(indexAssistant = b)
                        "topK" -> s.copy(topK = v.toInt())
                        "maxChars" -> s.copy(maxChars = v.toInt())
                        "maxAgeDays" -> s.copy(maxAgeDays = v.toInt())
                        "minSimilarity" -> s.copy(minSimilarity = v.toDouble())
                        "recencyWeight" -> s.copy(recencyWeight = v.toDouble())
                        "model" -> s.copy(model = if (v == "null" || v.isBlank()) null else v)
                        else -> return NativeOffloadResult(2, """{"error":"unknown_key","key":"$key"}""")
                    }
                    MemorySettings.save(context, updated)
                    ok(JSONObject().put("ok", true).put("settings", JSONObject(updated.toJson())), args)
                }
                "recall" -> {
                    val q = args.positional.drop(1).joinToString(" ").trim()
                    if (q.isEmpty()) return NativeOffloadResult(2, "lucia-memory: recall needs a query")
                    if (!s.enabled) return ok(JSONObject().put("enabled", false).put("block", ""), args)
                    // Движок из process-level кэша: освобождается в finally даже при
                    // исключении внутри search (раньше engine?.close() стоял после — сессия утекала).
                    val hits = embeddings.withEngine(s.model) { engine ->
                        index.search(q, engine, s, args.get("session") ?: request.sessionId)
                    }
                    val block = index.render(hits, s.maxChars)
                    ok(JSONObject().put("hits", hits.size).put("chars", block.length)
                        .put("block", if (args.hasFlag("raw")) block else JSONObject.quote(block)), args)
                }
                "forget" -> {
                    when {
                        args.hasFlag("all") -> index.clear()
                        else -> index.forgetSession(args.get("session") ?: request.sessionId ?: "")
                    }
                    ok(JSONObject().put("ok", true).put("indexed", index.count()), args)
                }
                else -> NativeOffloadResult(2, "lucia-memory: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Exception) {
            NativeOffloadResult(1, JSONObject().put("error", e.message ?: "failed").toString())
        }
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(), args))

    private companion object {
        val HELP = """
            lucia-memory status
            lucia-memory set <key> <value>
            lucia-memory recall <query> [--session ID] [--raw]
            lucia-memory forget [--session ID | --all]
        """.trimIndent()
    }
}
