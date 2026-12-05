package com.openminis.app.network

/**
 * Why the node is where it is, in words a person can act on.
 *
 * Two failures look identical from the outside ("it says not logged in and
 * nothing happens") and need opposite fixes:
 *
 *  - **the sign-in URL went stale** — tsnet mints one at start and keeps
 *    waiting on it; a restart mints a new one, and the old link is dead, so
 *    signing in again looks broken. (See TailscaleLoginFlow's FIX-261021-11.)
 *  - **the control connection cannot stay open** — registration succeeds
 *    (`machineAuthorized=true`), then `/machine/map`, the long poll that
 *    delivers the netmap, dies with `read: connection timed out` on some
 *    carriers and corporate proxies. The node stays NeedsLogin forever even
 *    though the device is authorised in the tailnet.
 *
 * Neither is visible in [TailscaleStatus]: both read `NeedsLogin` with no IP
 * address. This tracker turns elapsed time and the last auth URL into a
 * concrete hint, so the app (and an agent reading `network.tailscale.status`)
 * can say what to do instead of "try again".
 */
object TailscaleDiagnosis {

    /** A sign-in URL nobody used within this window is treated as stale. */
    const val STALE_URL_MS = 10 * 60_000L

    /** NeedsLogin this long without a URL almost always means a blocked map. */
    const val SILENT_MS = 45_000L

    data class Snapshot(
        val needsLoginForMs: Long = 0,
        val urlAgeMs: Long? = null,
        val authKeyUsed: Boolean = false,
        val hint: String? = null,
    )

    private var needsLoginSince: Long? = null
    private var url: String? = null
    private var urlMintedAt: Long = 0
    private var authKeyUsedAt: Long? = null
    private var disconnectedSince: Long = System.currentTimeMillis()

    /** Called by [TailscaleNode.start]: remembers whether a key was offered. */
    @Synchronized
    fun noteStart(authKeyProvided: Boolean, now: Long = System.currentTimeMillis()) {
        authKeyUsedAt = if (authKeyProvided) now else null
        url = null
        urlMintedAt = 0
    }

    @Synchronized
    fun reset() {
        needsLoginSince = null
        url = null
        urlMintedAt = 0
        authKeyUsedAt = null
        disconnectedSince = System.currentTimeMillis()
    }

    /**
     * Feeds one polled status in and returns what a person should be told.
     * Cheap and idempotent: Settings already polls every couple of seconds.
     */
    @Synchronized
    fun update(st: TailscaleStatus, now: Long = System.currentTimeMillis()): Snapshot {
        if (!st.needsLogin) {
            needsLoginSince = null
            url = null
            urlMintedAt = 0
            if (st.isLoggedIn) {
                authKeyUsedAt = null
                disconnectedSince = now
            }
            return Snapshot(hint = null)
        }

        if (needsLoginSince == null) {
            needsLoginSince = now
            // A node that was fine and fell back to NeedsLogin has a stale
            // identity: the URL it prints next is the only way back in.
            if (url == null) disconnectedSince = now
        }
        val auth = st.authURL
        if (!auth.isNullOrEmpty() && auth != url) {
            url = auth
            urlMintedAt = now
        }

        val needsFor = now - (needsLoginSince ?: now)
        val urlAge = if (url != null && urlMintedAt > 0) now - urlMintedAt else null

        val hint = when {
            st.loginError != null ->
                "Вход не завершился: ${st.loginError}. Открой Sign In заново — он выдаст новую ссылку."

            urlAge != null && urlAge > STALE_URL_MS ->
                "Ссылка для входа создана ${urlAge / 60_000} мин назад и, скорее всего, уже недействительна. " +
                    "Открой Sign In заново, чтобы получить свежую."

            authKeyUsedAt != null && needsFor > SILENT_MS ->
                "Ключ передан, но узел так и не вошёл. Либо ключ истёк или отозван, либо сеть не даёт " +
                    "удержать соединение с координатором (признак — таймауты на /machine/map). " +
                    "Проверь ключ, попробуй другую сеть."

            url == null && needsFor > SILENT_MS ->
                "Узел не получил ни ссылку для входа, ни карту сети. Обычно это значит, что сеть " +
                    "(мобильный оператор, корпоративный прокси) обрывает длительное соединение с координатором. " +
                    "Смени сеть или задай ключ доступа."

            url != null && needsFor > 2 * 60_000L ->
                "Ссылка ждёт входа. Если ты уже вошёл, а состояние не меняется — сеть не пускает карту " +
                    "сети; попробуй другую сеть или ключ доступа."

            else -> null
        }
        return Snapshot(needsLoginForMs = needsFor, urlAgeMs = urlAge, authKeyUsed = authKeyUsedAt != null, hint = hint)
    }
}