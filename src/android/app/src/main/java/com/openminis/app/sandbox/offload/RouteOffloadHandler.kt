package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.router.ModelRouter
import com.openminis.app.router.RouterPolicy
import com.openminis.app.router.TaskSignals
import com.openminis.app.router.Tier
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * android-route — какая модель нужна для этой задачи.
 *
 *   android-route explain <text>       что выбрал бы роутер и почему
 *   android-route policy               текущая политика
 *   android-route mode <auto|strong|economy|local-only|off>
 *   android-route set <tier> <model>   назначить модель уровню
 *   android-route fail <tier>          отметить провал уровня (следующая задача пойдёт выше)
 *   android-route log [--limit N]      журнал решений
 *
 * Решает по форме задачи, без обращения к модели: микросекунды, бесплатно.
 * Ошибся — эскалация: результат проверяется, и при провале задача уходит на уровень выше.
 */
class RouteOffloadHandler(private val context: Context) : NativeOffloadHandler {

    private val policyFile by lazy { File(context.filesDir, "router.json") }
    private val logFile by lazy { File(context.filesDir, "router.log") }

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("image", "audio", "remove"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        val sub = args.positional.firstOrNull() ?: "policy"

        return try {
            when (sub) {
                "policy" -> ok(readPolicyJson(), args)
                "explain" -> {
                    val text = args.positional.drop(1).joinToString(" ")
                    if (text.isBlank()) return NativeOffloadResult(2, "android-route: explain needs text\n$HELP")
                    val p = loadPolicy()
                    val s = TaskSignals.of(text, args.hasFlag("image"), args.hasFlag("audio"))
                    val d = ModelRouter(p).route(s, lastFail())
                    appendLog(text, d.toJson())
                    ok(JSONObject().put("signals", s.toJson()).put("decision", d.toJson()), args)
                }
                "mode" -> {
                    val m = args.positional.getOrNull(1)?.lowercase()
                        ?: return NativeOffloadResult(2, "android-route: mode needs a value\n$HELP")
                    if (m !in setOf("auto", "strong", "economy", "local-only", "off"))
                        return error("bad_mode", m)
                    val o = readPolicyJson().put("mode", m)
                    savePolicy(o)
                    ok(JSONObject().put("ok", true).put("mode", m), args)
                }
                "set" -> {
                    val tier = args.positional.getOrNull(1)?.lowercase()
                    val model = args.positional.getOrNull(2)
                    if (tier == null || model == null) return NativeOffloadResult(2, "android-route: set <tier> <model>\n$HELP")
                    if (Tier.entries.none { it.name.lowercase() == tier }) return error("bad_tier", tier)
                    val o = readPolicyJson()
                    val models = o.optJSONObject("models") ?: JSONObject().also { o.put("models", it) }
                    models.put(tier, model)
                    savePolicy(o)
                    ok(JSONObject().put("ok", true).put("tier", tier).put("model", model), args)
                }
                "privacy" -> {
                    val mode = args.positional.getOrNull(1)?.lowercase()
                        ?: return ok(JSONObject()
                            .put("private_mode", readPolicyJson().optString("private_mode", "local"))
                            .put("private_model", readPolicyJson().optString("private_model"))
                            .put("trusted_providers", readPolicyJson().optJSONArray("trusted_providers") ?: JSONArray()), args)
                    if (mode !in setOf("local", "pinned", "off")) return error("bad_mode", mode)
                    val o = readPolicyJson().put("private_mode", mode)
                    if (mode == "pinned") {
                        val model = args.positional.getOrNull(2)
                            ?: return error("model_required", "privacy pinned <model-id>")
                        o.put("private_model", model)
                    }
                    savePolicy(o)
                    ok(JSONObject().put("ok", true).put("private_mode", mode)
                        .put("private_model", o.optString("private_model")), args)
                }
                "trust" -> {
                    val provider = args.positional.getOrNull(1)
                        ?: return error("provider_required", "trust <provider-id>")
                    val o = readPolicyJson()
                    val arr = o.optJSONArray("trusted_providers") ?: JSONArray().also { o.put("trusted_providers", it) }
                    val existing = (0 until arr.length()).map { arr.getString(it) }
                    if (args.hasFlag("remove")) {
                        val kept = JSONArray(); existing.filter { it != provider }.forEach { kept.put(it) }
                        o.put("trusted_providers", kept)
                    } else if (provider !in existing) arr.put(provider)
                    savePolicy(o)
                    ok(JSONObject().put("ok", true).put("trusted_providers", o.optJSONArray("trusted_providers")), args)
                }
                "fail" -> {
                    val tier = args.positional.getOrNull(1)?.uppercase() ?: return error("bad_tier", "missing")
                    context.getSharedPreferences("lucia_router", Context.MODE_PRIVATE)
                        .edit().putString("last_fail", tier).apply()
                    ok(JSONObject().put("ok", true).put("last_fail", tier), args)
                }
                "log" -> {
                    val limit = (args.get("limit")?.toIntOrNull() ?: 20).coerceIn(1, 200)
                    val lines = if (logFile.exists()) logFile.readLines().takeLast(limit) else emptyList()
                    val arr = JSONArray()
                    lines.forEach { runCatching { arr.put(JSONObject(it)) } }
                    ok(JSONObject().put("count", arr.length()).put("decisions", arr), args)
                }
                else -> NativeOffloadResult(2, "android-route: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            error("internal", e.message ?: "unknown")
        }
    }

    private fun readPolicyJson(): JSONObject =
        if (policyFile.exists()) runCatching { JSONObject(policyFile.readText()) }.getOrDefault(JSONObject())
        else JSONObject().put("mode", "auto").put("models", JSONObject())

    private fun savePolicy(o: JSONObject) { policyFile.writeText(o.toString(2)) }

    private fun loadPolicy(): RouterPolicy = RouterPolicy.fromJson(readPolicyJson())

    private fun lastFail(): Tier? {
        val v = context.getSharedPreferences("lucia_router", Context.MODE_PRIVATE).getString("last_fail", null)
        return v?.let { runCatching { Tier.valueOf(it) }.getOrNull() }
    }

    private fun appendLog(text: String, decision: JSONObject) {
        runCatching {
            val line = JSONObject().put("ts", System.currentTimeMillis())
                .put("chars", text.length).put("decision", decision)
            logFile.appendText(line.toString() + "\n")
            if (logFile.length() > 512_000) {
                val keep = logFile.readLines().takeLast(500)
                logFile.writeText(keep.joinToString("\n") + "\n")
            }
        }
    }

    private fun ok(body: JSONObject, args: OffloadArgs) =
        NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")

    private fun error(code: String, message: String) =
        NativeOffloadResult(1, JSONObject().put("error", code).put("message", message).toString() + "\n")

    private companion object {
        val HELP = """
            android-route — which model this task needs. Rules, not guesses.

              android-route explain <text> [--image] [--audio]
              android-route policy | mode <auto|strong|economy|local-only|off>
              android-route set <local|cheap|strong|vision|audio> <model-id>
              android-route privacy [local|off|pinned <model-id>]
              android-route trust <provider-id> [--remove]
              android-route fail <tier>       mark a failure; next task goes one level up
              android-route log [--limit N]

            Hard rules first: modality, then privacy, then budget, then difficulty.
            Privacy is the owner's choice: local only, one pinned model (e.g. domestic
            provider, no cross-border transfer), or off — general rules apply.
            Every decision is logged with its reason.
        """.trimIndent()
    }
}
