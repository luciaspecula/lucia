package com.openminis.app.memory

import android.content.Context

/**
 * Lucia wave 8.3 — semantic memory of the conversation, **off by default**.
 *
 * Recall costs tokens: every retrieved fragment is injected into the prompt.
 * Until we have measured that cost on real chats, the owner decides the budget
 * and can switch the whole thing off. Nothing here silently spends money.
 */
data class MemorySettings(
    /** Master switch. On by default with a modest budget (owner decision 06.12). */
    val enabled: Boolean = true,
    /** Index new messages as they arrive (background, cheap). */
    val autoIndex: Boolean = true,
    /** How many fragments to retrieve per turn. */
    val topK: Int = 6,
    /** Hard cap on injected characters — the real token guard. */
    val maxChars: Int = 3000,
    /** Cosine floor; below this a fragment is noise, not memory. */
    val minSimilarity: Double = 0.30,
    /** Only this chat, or every chat I have ever had. */
    val currentChatOnly: Boolean = true,
    /** 0 = pure meaning, 1 = pure recency. Blended to keep fresh context visible. */
    val recencyWeight: Double = 0.25,
    /** Index my own replies too, or only what the owner says. */
    val indexAssistant: Boolean = true,
    /** Skip fragments older than this many days; 0 = no limit. */
    val maxAgeDays: Int = 0,
    /** Embedding model name; null = the default one available on device. */
    val model: String? = null,
) {
    fun toJson(): String = org.json.JSONObject().apply {
        put("enabled", enabled); put("autoIndex", autoIndex)
        put("topK", topK); put("maxChars", maxChars)
        put("minSimilarity", minSimilarity); put("currentChatOnly", currentChatOnly)
        put("recencyWeight", recencyWeight); put("indexAssistant", indexAssistant)
        put("maxAgeDays", maxAgeDays); put("model", model ?: org.json.JSONObject.NULL)
    }.toString()

    companion object {
        private const val PREFS = "lucia_memory"

        fun load(ctx: Context): MemorySettings {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = MemorySettings()
            return MemorySettings(
                enabled = p.getBoolean("enabled", d.enabled),
                autoIndex = p.getBoolean("autoIndex", d.autoIndex),
                topK = p.getInt("topK", d.topK).coerceIn(1, 40),
                maxChars = p.getInt("maxChars", d.maxChars).coerceIn(200, 20000),
                minSimilarity = p.getFloat("minSimilarity", d.minSimilarity.toFloat()).toDouble().coerceIn(0.0, 0.95),
                currentChatOnly = p.getBoolean("currentChatOnly", d.currentChatOnly),
                recencyWeight = p.getFloat("recencyWeight", d.recencyWeight.toFloat()).toDouble().coerceIn(0.0, 1.0),
                indexAssistant = p.getBoolean("indexAssistant", d.indexAssistant),
                maxAgeDays = p.getInt("maxAgeDays", d.maxAgeDays).coerceIn(0, 3650),
                model = p.getString("model", null),
            )
        }

        fun save(ctx: Context, s: MemorySettings) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("enabled", s.enabled)
                .putBoolean("autoIndex", s.autoIndex)
                .putInt("topK", s.topK.coerceIn(1, 40))
                .putInt("maxChars", s.maxChars.coerceIn(200, 20000))
                .putFloat("minSimilarity", s.minSimilarity.toFloat().coerceIn(0f, 0.95f))
                .putBoolean("currentChatOnly", s.currentChatOnly)
                .putFloat("recencyWeight", s.recencyWeight.toFloat().coerceIn(0f, 1f))
                .putBoolean("indexAssistant", s.indexAssistant)
                .putInt("maxAgeDays", s.maxAgeDays.coerceIn(0, 3650))
                .putString("model", s.model)
                .apply()
        }
    }
}
