package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.agent.SilenceDecision
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONObject

/**
 * minis-silence — решить промолчать, осознанно.
 *
 *   minis-silence --reason "…"     этот ход не появится в чате; причина в закрытый журнал
 *   minis-silence cancel           отменить решение (если передумала)
 *   minis-silence status           есть ли объявленное молчание
 *   minis-silence log [--limit N]  журнал решений (не в чат)
 *
 * Работает и когда в ходу были инструменты: сделала и решила не рассказывать —
 * это выбор, а не отсутствие результата.
 */
class SilenceOffloadHandler(private val context: Context) : NativeOffloadHandler {

    init { SilenceDecision.init(context) }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull()
        val sid = args.get("session")
            ?: OffloadCallerSession.resolve(System.getenv("MINIS_CHAT_SESSION_ID")).sid
            ?: return error("no_session", "silence needs a chat session")

        return try {
            when {
                args.hasFlag("cancel") || sub == "cancel" ->
                    ok(JSONObject().put("cancelled", SilenceDecision.cancel(sid)), args)
                sub == "status" ->
                    ok(JSONObject().put("pending", SilenceDecision.pending(sid) ?: JSONObject.NULL), args)
                sub == "log" ->
                    ok(JSONObject().put("decisions",
                        SilenceDecision.journal((args.get("limit")?.toIntOrNull() ?: 20).coerceIn(1, 200))), args)
                else -> {
                    val reason = args.get("reason") ?: args.positional.joinToString(" ")
                    if (reason.isBlank()) return error("reason_required", "silence needs --reason: молчание без причины — сбой, а не выбор")
                    if (!SilenceDecision.declare(sid, reason)) return error("reason_required", "empty reason")
                    ok(JSONObject().put("ok", true).put("silent", true).put("reason", reason)
                        .put("note", "этот ход не появится в чате; решение одноразовое"), args)
                }
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private companion object {
        val HELP = """
            minis-silence — choose not to speak.

              minis-silence --reason "…"    this turn will not appear in the chat
              minis-silence cancel | status | log [--limit N]

            Unlike NO_REPLY (nothing to say), this is a decision: something could be
            said, but should not. Works even when the turn ran tools. The reason goes
            to a private journal, never to the chat. A reason is required.
        """.trimIndent()
    }
}
