package com.openminis.app.debug

import android.content.Context
import com.openminis.app.agent.potok.CmfDecision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * [T-potok-cmf-debug] Прямой вопрос локальной модели cortiq (CMF) с телефона:
 * `debug.potok.cmfDecide {skill, text}` → label / confidence / action /
 * probabilities — тот же [CmfDecision.decide], что зовёт SystemOne.probeV1.
 * Позволяет проверить навыки potok-say / potok-genre (и любые другие в файле)
 * без экрана настроек — и Люсе из песочницы по loopback.
 */
internal object PotokDebugMethods {

    val names: Set<String> = setOf("debug.potok.cmfDecide")

    suspend fun dispatch(context: Context, method: String, params: JSONObject): Any =
        withContext(Dispatchers.IO) {
            when (method) {
                "debug.potok.cmfDecide" -> {
                    val skill = params.optString("skill", "potok-say").ifEmpty { "potok-say" }
                    val text = params.optString("text", "")
                    if (text.isEmpty()) {
                        throw RPCException(-32602, "text is required (the situation, in words)")
                    }
                    val available = CmfDecision.isAvailable(context)
                    val v = CmfDecision.decide(context, skill, text)
                    JSONObject().apply {
                        put("skill", skill)
                        put("available", available)
                        if (v == null) {
                            put("verdict", JSONObject.NULL)
                        } else {
                            put("label", v.label)
                            put("confidence", v.confidence)
                            put("action", v.action)
                            put("probabilities", JSONObject(v.probabilities))
                        }
                    }
                }
                else -> throw RPCException(-32601, "Method not found: $method")
            }
        }

    private fun spec(
        name: String,
        description: String,
        params: List<DebugMethodRegistry.ParamSpec>,
        returns: String,
        example: JSONObject,
    ) = DebugMethodRegistry.MethodSpec(name, description, params, returns, example)

    private fun p(name: String, type: String, required: Boolean, description: String, default: Any? = null) =
        DebugMethodRegistry.ParamSpec(name, type, required, default, description)

    val specs: List<DebugMethodRegistry.MethodSpec> by lazy {
        listOf(
            spec(
                "debug.potok.cmfDecide",
                "[T-potok-cmf-debug] Ask the local cortiq (CMF) model directly on the phone: same CmfDecision.decide as SystemOne.probeV1. Returns label/confidence/action/probabilities of the skill, or verdict:null when the binary/model is missing or the call failed.",
                listOf(
                    p("skill", "string", false, "Skill id in the model file: potok-say (default), potok-genre, banking77, clinc150, massive.", "potok-say"),
                    p("text", "string", true, "The situation text (for potok-say/potok-genre — the words form from SystemOne.situationText)."),
                ),
                "{skill, available, label?, confidence?, action?, probabilities?, verdict}",
                JSONObject().put("skill", "potok-say")
                    .put("text", "Канал «социальное». Сила влечения: очень сильный. Сейчас утро. Усталость: небольшая."),
            ),
        )
    }
}
