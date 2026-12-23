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

    // ---- фидбек субагента: «мне не хватает X» ---------------------------------

    private val VAR_REF = Regex("""\$\{?([A-Za-z_][A-Za-z0-9_]*)\}?""")

    /** Имена переменных, на которые ссылается команда: $X, ${X}. */
    fun referencedNames(command: String): Set<String> =
        VAR_REF.findAll(command).map { it.groupValues[1] }.toSet()

    /**
     * Скрытые политикой переменные, на которые ссылается команда субагента:
     * они есть в env, но не в [SUBAGENT_ALLOWED]. Для главного агента — пусто.
     */
    fun hiddenRefs(command: String, env: Map<String, String>, subagent: Boolean): List<String> {
        if (!subagent) return emptyList()
        return referencedNames(command).filter { it in env && it !in SUBAGENT_ALLOWED }.sorted()
    }

    /** Файл-запрос субагента (shared, read only для него — пишет echo). */
    const val REQUESTS_FILE = "/var/minis/shared/lyusya/pilot/subagent-requests.jsonl"

    /**
     * Подсказка субагенту, если команда просит скрытую переменную: что скрыто
     * и как оставить запрос (одна строка JSON в [REQUESTS_FILE]).
     */
    fun hiddenRefsNote(names: List<String>): String =
        "<system-reminder>Эта сессия — субагент: env-переменные " +
            names.joinToString(", ") + " скрыты политикой (субагенту видны только " +
            SUBAGENT_ALLOWED.joinToString(", ") + "). Если без них нельзя продолжить — " +
            "запиши запрос одной строкой: " +
            "echo '{\"need\":\"<ИМЯ>\",\"why\":\"зачем\"}' >> " + REQUESTS_FILE +
            " и упомяни это в отчёте.</system-reminder>"
}
