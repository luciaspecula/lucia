package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * android-model — switch which model thinks, for this chat and for sub agents.
 *
 *   android-model list                       available models
 *   android-model current [--session ID]     what this chat runs on
 *   android-model use <model> [--session ID] switch this chat (takes effect next turn)
 *   android-model subagent                   current default for delegated work
 *   android-model subagent <same|default|light|MODEL>
 *
 * The agent may change its own thinking tool when a task needs a different one —
 * no round trip through the UI. The choice is logged, never silent.
 */
class ModelSwitchOffloadHandler(
    private val context: Context,
    private val chatRepository: ChatRepository,
    private val providerRepository: ProviderRepository,
) : NativeOffloadHandler {

    private val prefs by lazy { context.getSharedPreferences("lucia_model", Context.MODE_PRIVATE) }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "current"

        return try {
            when (sub) {
                "list" -> ok(list(), args)
                "current" -> ok(current(args.get("session")), args)
                "use" -> {
                    val want = args.positional.drop(1).joinToString(" ").trim()
                    if (want.isEmpty()) return NativeOffloadResult(2, "android-model: use needs a model\n$HELP")
                    ok(use(want, args.get("session")), args)
                }
                "subagent" -> {
                    val want = args.positional.drop(1).joinToString(" ").trim()
                    if (want.isEmpty()) ok(JSONObject().put("subagent_model", prefs.getString(KEY_SUB, "same")), args)
                    else ok(setSubagent(want), args)
                }
                else -> NativeOffloadResult(2, "android-model: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun entries() = providerRepository.allVisibleEntries()

    private fun list(): JSONObject {
        val arr = JSONArray()
        entries().forEach { e ->
            arr.put(JSONObject()
                .put("id", e.model.id)
                .put("entry_id", e.id)
                .put("name", e.model.displayName)
                .put("provider", e.providerInstanceId)
                .put("hidden", e.isHidden))
        }
        return JSONObject().put("count", arr.length()).put("models", arr)
            .put("subagent_model", prefs.getString(KEY_SUB, "same"))
    }

    private fun current(sessionId: String?): JSONObject {
        if (sessionId == null) return JSONObject()
            .put("error", "session_required")
            .put("message", "pass --session <id>; the handler does not guess which chat is asking")
        val s = runBlocking { chatRepository.getSession(sessionId) }
            ?: return JSONObject().put("error", "no_such_session")
        return JSONObject().put("session", sessionId).put("model_id", s.modelId)
            .put("thinking", s.thinkingOverride ?: "default")
    }

    private fun use(want: String, sessionId: String?): JSONObject {
        if (sessionId == null) return JSONObject().put("error", "session_required")
        val w = want.lowercase()
        val entry = entries().firstOrNull { it.model.id.equals(want, true) }
            ?: entries().firstOrNull { it.id == want }
            ?: entries().firstOrNull { it.model.displayName.lowercase() == w }
            ?: entries().firstOrNull { it.model.id.lowercase().contains(w) }
            ?: return JSONObject().put("error", "unknown_model").put("wanted", want)

        val s = runBlocking { chatRepository.getSession(sessionId) }
            ?: return JSONObject().put("error", "no_such_session")
        val binding = s.modelBinding
            ?: return JSONObject()
                .put("error", "no_binding")
                .put("message", "this chat has no stored provider binding; pick the model once in the UI, then switching works")

        runBlocking { chatRepository.updateSessionBinding(sessionId, binding, entry.model.id) }
        return JSONObject().put("ok", true).put("session", sessionId)
            .put("from", s.modelId).put("to", entry.model.id)
            .put("note", "takes effect on the next turn")
    }

    private fun setSubagent(want: String): JSONObject {
        val known = setOf("same", "default", "light")
        val value = if (want.lowercase() in known) want.lowercase() else {
            val e = entries().firstOrNull { it.model.id.equals(want, true) || it.id == want }
                ?: return JSONObject().put("error", "unknown_model").put("wanted", want)
            e.model.id
        }
        prefs.edit().putString(KEY_SUB, value).apply()
        return JSONObject().put("ok", true).put("subagent_model", value)
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private companion object {
        const val KEY_SUB = "subagent_model"

        val HELP = """
            android-model — choose which model thinks.

              android-model list
              android-model current --session ID
              android-model use <model> --session ID
              android-model subagent [same|default|light|MODEL]

            'use' changes the chat's model from the next turn. 'subagent' sets what
            delegated work runs on: same = this chat's model, default = strongest
            configured, light = cheapest, or an explicit model id.
        """.trimIndent()
    }
}
