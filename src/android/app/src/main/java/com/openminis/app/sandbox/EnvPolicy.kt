package com.openminis.app.sandbox

/**
 * [E-credential-separation] Политика выдачи env-переменных (§9 п.4, NOCA-идея).
 *
 * Ключи живут в env песочницы; раньше их видел любой shell — и главный агент,
 * и субагент. Теперь субагент получает из env только белый список
 * ([SUBAGENT_ALLOWED] — то, без чего не собрать и не запушить), а всё
 * секретное (KEY/TOKEN/PASS/SECRET/CRED/AUTH) — нет. Главный агент — как было.
 *
 * Чистая логика: без Android, покрыто JVM-тестами.
 */
object EnvPolicy {

    /** По подстроке в имени: KEY, TOKEN, PASS, SECRET, CRED, AUTH. */
    private val SECRET_HINTS = listOf("KEY", "TOKEN", "PASS", "SECRET", "CRED", "AUTH")

    /**
     * Что видит субагентская сессия: только то, что нужно для сборки/пуша.
     * Остальные секреты (OPENCODE_GO_KEY и т.п.) субагенту не выдаются.
     */
    val SUBAGENT_ALLOWED: Set<String> = setOf("MAC_SSH_PASSWORD", "GITHUB_TOKEN")

    fun isSecretName(name: String): Boolean =
        SECRET_HINTS.any { name.uppercase().contains(it) }

    /**
     * Фильтр env для сессии: главный агент получает всё как было,
     * субагент — только [SUBAGENT_ALLOWED].
     */
    fun forSession(env: Map<String, String>, subagent: Boolean): Map<String, String> {
        if (!subagent) return env
        return env.filterKeys { it in SUBAGENT_ALLOWED }
    }
}
