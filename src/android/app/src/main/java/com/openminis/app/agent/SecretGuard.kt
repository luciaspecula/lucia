package com.openminis.app.agent

/**
 * [T-composer-secret-guard] Подсказка перед отправкой: если в тексте похоже на
 * секрет (API-ключ, номер карты, приватный ключ, пароль) — сначала спросить.
 * Идея взята у makes-sense/keyboard-36kb (guard: Enter держится на сообщении с
 * секретом, второе нажатие всё равно отправляет) — правило, без модели.
 *
 * Возвращает человекочитаемое описание, что именно нашлось (для диалога), или
 * null — обычный текст. Не «блокировка»: пользователь всегда может подтвердить.
 */
object SecretGuard {

    private val PATTERNS: List<Pair<String, Regex>> = listOf(
        "приватный ключ" to Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        "ключ API (OpenAI)" to Regex("\\bsk-[A-Za-z0-9_\\-]{20,}"),
        "токен GitHub" to Regex("\\b(ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}"),
        "токен GitHub" to Regex("\\bgithub_pat_[A-Za-z0-9_]{20,}"),
        "ключ Google API" to Regex("\\bAIza[0-9A-Za-z_\\-]{30,}"),
        "ключ AWS" to Regex("\\bAKIA[0-9A-Z]{16}\\b"),
        "токен Slack" to Regex("\\bxox[baprs]-[A-Za-z0-9\\-]{10,}"),
        "токен GitLab" to Regex("\\bglpat-[A-Za-z0-9_\\-]{16,}"),
        "Bearer-токен" to Regex("(?i)\\bBearer\\s+[A-Za-z0-9._\\-]{20,}"),
        "JWT" to Regex("\\beyJ[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}\\."),
        "пароль" to Regex(
            "(?i)\\b(?:password|passwd|pwd|api[_-]?key|secret|token)\\s*[:=]\\s*\\S{6,}",
        ),
        "длинный токен" to Regex(
            "\\b(?=[A-Za-z0-9+/_\\-]{30,}\\b)(?=.*[A-Z])(?=.*[a-z])(?=.*\\d)[A-Za-z0-9+/_\\-]{30,}\\b",
        ),
    )

    /** \b у кириллицы в Kotlin-регексе не работает — отсекаем вручную через (?<!\\p{L}). */
    private val RU_PASSWORD = Regex(
        // В значении обязана быть хотя бы цифра: иначе «пин-код не помню»
        // ловится как «пин» + «-» + «код».
        "(?i)(?<!\\p{L})(?:пароль|пин-код|пин|код доступа)\\s*[:=]?\\s*(?=\\S*\\d)\\S{4,}",
    )

    /**
     * Проверить текст. null — обычный текст; строка — что именно похоже на секрет.
     */
    fun check(text: String): String? {
        if (text.isBlank()) return null
        for ((kind, re) in PATTERNS) {
            if (re.containsMatchIn(text)) return kind
        }
        if (RU_PASSWORD.containsMatchIn(text)) return "пароль"
        findCard(text)?.let { return "номер карты (…${it.takeLast(4)})" }
        return null
    }

    /** Номер карты: 13–19 цифр (можно группами через пробел/дефис) и Luhn сходится. */
    private fun findCard(text: String): String? {
        val re = Regex("(?<!\\d)(?:\\d[ \\-]?){12,18}\\d(?!\\d)")
        for (m in re.findAll(text)) {
            val digits = m.value.filter { it.isDigit() }
            if (digits.length in 13..19 && luhn(digits)) return digits
        }
        return null
    }

    private fun luhn(digits: String): Boolean {
        var sum = 0
        var alt = false
        for (ch in digits.reversed()) {
            var n = ch - '0'
            if (alt) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alt = !alt
        }
        return sum % 10 == 0
    }
}
