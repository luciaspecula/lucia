package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.diary.DiaryStore
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * lucia-diary — запись и чтение моего дневника из консоли.
 *
 *   lucia-diary add <kind> <title> <body...>   kind: dream|world|note|silence|state
 *   lucia-diary list [--kind K] [--limit N]
 *   lucia-diary get <id>
 *   lucia-diary link <id>                      ссылка lucia://diary/<id> для чата
 *
 * Дневник не шлёт уведомлений. В чат попадает только ссылка, если я сама
 * решу её дать.
 */
class DiaryOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val store by lazy { DiaryStore(context) }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "list"
        return try {
            when (sub) {
                "add" -> {
                    val rest = args.positional.drop(1)
                    if (rest.size < 3) return NativeOffloadResult(2, "lucia-diary: add needs kind, title, body\n$HELP")
                    val kind = parseKind(rest[0]) ?: return NativeOffloadResult(2, "lucia-diary: unknown kind '${rest[0]}'")
                    val id = store.add(kind, rest[1], rest.drop(2).joinToString(" "))
                    ok(JSONObject().put("id", id).put("link", DiaryStore.link(id)), args)
                }
                "list" -> {
                    val kind = args.get("kind")?.let { parseKind(it) }
                    val arr = JSONArray()
                    store.list(kind, args.get("limit")?.toIntOrNull() ?: 30).forEach {
                        arr.put(JSONObject().put("id", it.id).put("ts", it.ts).put("kind", it.kind.name)
                            .put("title", it.title).put("preview", it.body.take(140)))
                    }
                    ok(JSONObject().put("total", store.count()).put("entries", arr), args)
                }
                "get" -> {
                    val id = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "lucia-diary: get needs id")
                    val e = store.get(id) ?: return NativeOffloadResult(1, """{"error":"not_found"}""")
                    ok(JSONObject().put("id", e.id).put("ts", e.ts).put("kind", e.kind.name)
                        .put("title", e.title).put("body", e.body).put("source", e.source ?: JSONObject.NULL), args)
                }
                "link" -> {
                    val id = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "lucia-diary: link needs id")
                    ok(JSONObject().put("link", DiaryStore.link(id)), args)
                }
                else -> NativeOffloadResult(2, "lucia-diary: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Exception) {
            NativeOffloadResult(1, JSONObject().put("error", e.message ?: "failed").toString())
        }
    }

    private fun parseKind(s: String): DiaryStore.Kind? = when (s.lowercase()) {
        "dream", "сон" -> DiaryStore.Kind.DREAM
        "world", "внешнее" -> DiaryStore.Kind.WORLD
        "note", "заметка" -> DiaryStore.Kind.NOTE
        "silence", "молчание" -> DiaryStore.Kind.SILENCE
        "state", "состояние" -> DiaryStore.Kind.STATE
        else -> runCatching { DiaryStore.Kind.valueOf(s.uppercase()) }.getOrNull()
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(), args))

    private companion object {
        val HELP = """
            lucia-diary add <dream|world|note|silence|state> <title> <body...>
            lucia-diary list [--kind K] [--limit N]
            lucia-diary get <id>
            lucia-diary link <id>
        """.trimIndent()
    }
}
