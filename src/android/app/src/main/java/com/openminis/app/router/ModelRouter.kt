package com.openminis.app.router

import org.json.JSONObject

/**
 * Признаки задачи — считаются без модели, за микросекунды.
 *
 * Это тот же принцип, что у рефлекса в шлюзе: сначала дешёвая оценка,
 * и только потом, если нужно, дорогая. Роутер не думает о задаче —
 * он смотрит на её форму.
 */
data class TaskSignals(
    val chars: Int,
    val hasCode: Boolean,
    val hasImage: Boolean,
    val hasAudio: Boolean,
    val privateMarkers: Boolean,
    val verifiable: Boolean,
    val reasoningMarkers: Int,
    val routineMarkers: Int,
    val language: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("chars", chars).put("code", hasCode).put("image", hasImage).put("audio", hasAudio)
        .put("private", privateMarkers).put("verifiable", verifiable)
        .put("reasoning", reasoningMarkers).put("routine", routineMarkers).put("lang", language)

    companion object {
        private val REASON = listOf(
            "спроектируй", "архитектур", "докажи", "почему", "сравни", "выбери", "стратеги",
            "найди ошибку", "противореч", "оцени риск", "design", "prove", "trade-off", "why",
            "ревью", "разбери", "что не так", "план",
        )
        private val ROUTINE = listOf(
            "переведи", "сожми", "кратко", "переформатируй", "исправь опечатк", "список",
            "перечисли", "translate", "summarize", "reformat", "fix typo", "извлеки",
        )
        private val PRIVATE = listOf(
            "пароль", "password", "token", "ключ", "секрет", "паспорт", "диагноз", "жена", "сын", "дочь",
        )
        private val VERIFY = listOf("тест", "test", "компили", "build", "запусти", "проверь код", "lint")

        fun of(text: String, hasImage: Boolean = false, hasAudio: Boolean = false): TaskSignals {
            val t = text.lowercase()
            val cyrillic = t.count { it in 'а'..'я' || it == 'ё' }
            return TaskSignals(
                chars = text.length,
                hasCode = text.contains("```") || Regex("\\b(fun|class|def|import|SELECT|function)\\b").containsMatchIn(text),
                hasImage = hasImage,
                hasAudio = hasAudio,
                privateMarkers = PRIVATE.any { t.contains(it) },
                verifiable = VERIFY.any { t.contains(it) },
                reasoningMarkers = REASON.count { t.contains(it) },
                routineMarkers = ROUTINE.count { t.contains(it) },
                language = if (cyrillic > text.length / 8) "ru" else "en",
            )
        }
    }
}

/** Уровни моделей. Конкретные id назначаются в политике, не в коде. */
enum class Tier { LOCAL, CHEAP, STRONG, VISION, AUDIO }

data class RouteDecision(
    val tier: Tier,
    val modelId: String?,
    val reason: String,
    val escalateOnFail: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("tier", tier.name.lowercase())
        .put("model", modelId ?: JSONObject.NULL)
        .put("reason", reason)
        .put("escalate_on_fail", escalateOnFail)
}

/**
 * Политика роутера: режим, соответствия уровней моделям, бюджет.
 * Хранится JSON-файлом — правится без пересборки, как профили часов.
 */
data class RouterPolicy(
    val mode: String = "auto",              // auto | strong | economy | local-only | off
    val models: Map<Tier, String> = emptyMap(),
    val maxCharsLocal: Int = 1500,
    val budgetLeftRatio: Float = 1f,        // остаток лимита: 0..1
    /**
     * Что делать с личным:
     *   local  — только на устройстве (по умолчанию);
     *   pinned — конкретной моделью, которую выбрал владелец (например, отечественной:
     *            важно не «облако или нет», а куда уходят данные);
     *   off    — по общим правилам, владелец не считает это чувствительным.
     */
    val privateMode: String = "local",
    val privateModel: String? = null,
    /** Провайдеры, которым владелец доверяет юрисдикционно. Роутер не проверяет их сам. */
    val trustedProviders: List<String> = emptyList(),
) {
    companion object {
        fun fromJson(o: JSONObject): RouterPolicy {
            val m = mutableMapOf<Tier, String>()
            o.optJSONObject("models")?.let { mo ->
                Tier.entries.forEach { t -> mo.optString(t.name.lowercase()).takeIf { it.isNotEmpty() }?.let { m[t] = it } }
            }
            return RouterPolicy(
                mode = o.optString("mode", "auto"),
                models = m,
                maxCharsLocal = o.optInt("max_chars_local", 1500),
                budgetLeftRatio = o.optDouble("budget_left_ratio", 1.0).toFloat(),
                privateMode = o.optString("private_mode", "local"),
                privateModel = o.optString("private_model").takeIf { it.isNotEmpty() },
                trustedProviders = o.optJSONArray("trusted_providers")?.let { a ->
                    (0 until a.length()).map { a.getString(it) }
                } ?: emptyList(),
            )
        }
    }
}

/**
 * Роутер: форма задачи → уровень модели. Правила, не догадки.
 *
 * Порядок важен: сначала жёсткие ограничения (модальность, приватность),
 * потом экономика, и только в конце — оценка сложности.
 */
class ModelRouter(private val policy: RouterPolicy) {

    fun route(s: TaskSignals, lastFailureTier: Tier? = null): RouteDecision {
        if (policy.mode == "off" || policy.mode == "strong") {
            return pick(Tier.STRONG, "режим ${policy.mode}", false)
        }
        if (s.hasImage) return pick(Tier.VISION, "в запросе изображение", true)
        if (s.hasAudio) return pick(Tier.AUDIO, "в запросе звук", true)

        if (s.privateMarkers) {
            when (policy.privateMode) {
                "local" -> return pick(Tier.LOCAL, "личное: только на устройстве", false)
                "pinned" -> {
                    val id = policy.privateModel
                    if (id != null) {
                        return RouteDecision(Tier.STRONG, id,
                            "личное: закреплённая модель $id (выбор владельца)", false)
                    }
                    return pick(Tier.LOCAL, "личное: режим pinned, но модель не назначена — страховка локально", false)
                }
                // "off" — идём дальше по общим правилам
            }
        }
        if (policy.mode == "local-only") return pick(Tier.LOCAL, "режим local-only", false)

        // Провал дешёвой модели на похожей задаче — поднимаемся, а не повторяем.
        if (lastFailureTier == Tier.LOCAL || lastFailureTier == Tier.CHEAP) {
            return pick(Tier.STRONG, "предыдущая попытка на ${lastFailureTier.name.lowercase()} не прошла", false)
        }

        if (s.reasoningMarkers >= 1 && s.routineMarkers == 0) {
            return pick(Tier.STRONG, "задача на рассуждение (${s.reasoningMarkers} признак)", true)
        }
        if (s.hasCode && !s.verifiable) {
            return pick(Tier.STRONG, "код без проверяемого результата — цена ошибки высока", true)
        }
        if (policy.budgetLeftRatio < 0.15f && s.reasoningMarkers == 0) {
            return pick(Tier.CHEAP, "лимит на исходе, задача не требует рассуждения", true)
        }
        if (s.verifiable) {
            return pick(Tier.CHEAP, "результат проверяется тестами — дёшево, потом эскалация", true)
        }
        if (s.routineMarkers >= 1 && s.chars <= policy.maxCharsLocal) {
            return pick(Tier.LOCAL, "рутинная короткая задача", true)
        }
        if (s.routineMarkers >= 1) return pick(Tier.CHEAP, "рутинная задача, длинный вход", true)
        if (s.chars <= policy.maxCharsLocal) return pick(Tier.CHEAP, "короткий запрос без признаков сложности", true)
        return pick(Tier.STRONG, "длинный неоднозначный запрос", true)
    }

    private fun pick(tier: Tier, reason: String, escalate: Boolean): RouteDecision {
        val id = policy.models[tier] ?: policy.models[Tier.CHEAP] ?: policy.models[Tier.STRONG]
        val fallback = if (policy.models[tier] == null) " (уровень не назначен, взят запасной)" else ""
        return RouteDecision(tier, id, reason + fallback, escalate)
    }
}
