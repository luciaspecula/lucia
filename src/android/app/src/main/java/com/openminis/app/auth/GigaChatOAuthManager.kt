package com.openminis.app.auth

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * [T-gigachat-provider] GigaChat (Sber) credential manager — OAuth 2.0
 * `client_credentials`, not an interactive login.
 *
 * The user pastes the **Authorization Key** (base64 of `client_id:client_secret`,
 * generated at developers.sber.ru) into the ordinary API-key field. That key is
 * never sent to the inference endpoint: it is exchanged at
 * [OAUTH_URL] for a short-lived `access_token` (~30 min), which is cached in
 * the shared OAuth token slot and re-exchanged when it is about to expire.
 * The key's fingerprint is stored beside the token, so pasting a different
 * Authorization Key invalidates the cache instead of reusing a token that
 * belongs to the previous key.
 *
 * TLS: `api.giga.chat` is chained to the Russian Trusted Root CA, which is not
 * in Android's system store. The app trusts user-installed CAs for this host
 * (network_security_config base-config), so the root certificate has to be
 * installed on the device once.
 *
 * Pure response parsing lives in [TokenResponse] so it can be unit-tested
 * without Android.
 */
class GigaChatOAuthManager(
    context: Context,
    instanceId: String,
    private val authorizationKey: String,
) : OAuthManager(context, instanceId) {

    /** Pure, testable helpers for the token endpoint. */
    object TokenResponse {
        /**
         * Parse an access-token response into (accessToken, absolute expiry ms).
         * Sber answers with `expires_at` as epoch **milliseconds**; tolerate the
         * seconds spelling and a plain `expires_in` so a format tweak does not
         * break the parser. Returns null when no access_token is present.
         */
        fun parse(json: JSONObject, nowMs: Long): Pair<String, Long>? {
            val token = json.optString("access_token", "")
            if (token.isEmpty()) return null
            val expiresAt = json.optLong("expires_at", 0L)
            val expireAtMs = when {
                expiresAt > nowMs -> expiresAt
                expiresAt > 0L -> nowMs + expiresAt * 1000L
                else -> {
                    val expiresIn = json.optLong("expires_in", 0L)
                    if (expiresIn > 0L) nowMs + expiresIn * 1000L else nowMs + 25 * 60 * 1000L
                }
            }
            return token to expireAtMs
        }

        /** Stable short fingerprint of the Authorization Key (never the key itself). */
        fun fingerprint(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8))
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }
    }

    companion object {
        private const val TAG = "GigaChatOAuth"

        /** OAuth token endpoint (client_credentials, RqUID header). */
        const val OAUTH_URL = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"

        /** OpenAI-compatible inference base (includes /v1). */
        const val API_BASE = "https://api.giga.chat/v1"

        /** Scope for a personal (freemium) GigaChat account. */
        const val SCOPE = "GIGACHAT_API_PERS"

        /** Refresh when less than this remains (tokens live ~30 min). */
        private const val REFRESH_BUFFER_MS = 90_000L

        private val refreshMutexes = ConcurrentHashMap<String, Mutex>()
        private fun mutexFor(instanceId: String): Mutex =
            refreshMutexes.getOrPut(instanceId) { Mutex() }
    }

    // No interactive flow: only the abstract surface inherited from OAuthManager.
    override val authURL: String = OAUTH_URL
    override val tokenURL: String = OAUTH_URL
    override val clientId: String = ""
    override val clientSecret: String? = null
    override val callbackPort: Int = 0
    override val redirectPath: String = ""
    override val scopes: String = SCOPE

    /** The Authorization Key is what "authenticated" means here. */
    override fun isAuthenticated(): Boolean = authorizationKey.isNotBlank()

    override suspend fun validAccessToken(): String? = withContext(Dispatchers.IO) {
        loadManualBearerToken()?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        if (authorizationKey.isBlank()) return@withContext null
        val fp = TokenResponse.fingerprint(authorizationKey)
        val stored = loadStoredTokens()
        if (stored != null) {
            val token = stored.optString("access_token", "")
            val expireAt = stored.optLong("expire_at", 0L)
            val sameKey = stored.optString("key_fp", "") == fp
            if (sameKey && token.isNotEmpty() &&
                expireAt - System.currentTimeMillis() > REFRESH_BUFFER_MS
            ) {
                return@withContext token
            }
        }
        exchange(fp)
    }

    /** Single-flight exchange of the Authorization Key for an access token. */
    private suspend fun exchange(fp: String): String? = withContext(Dispatchers.IO) {
        val mutex = mutexFor(instanceId)
        mutex.withLock {
            // Another caller may have exchanged while we waited for the lock.
            loadStoredTokens()?.let { stored ->
                val token = stored.optString("access_token", "")
                val expireAt = stored.optLong("expire_at", 0L)
                if (stored.optString("key_fp", "") == fp && token.isNotEmpty() &&
                    expireAt - System.currentTimeMillis() > REFRESH_BUFFER_MS
                ) {
                    Log.d(TAG, "exchange coalesced — fresh token already stored")
                    return@withLock token
                }
            }
            try {
                val form = "grant_type=client_credentials&scope=$SCOPE"
                val request = Request.Builder()
                    .url(OAUTH_URL)
                    .header("Authorization", "Basic $authorizationKey")
                    .header("RqUID", UUID.randomUUID().toString())
                    .header("Accept", "application/json")
                    .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()
                val response = httpClient.newCall(request).execute()
                val code = response.code
                val body = response.body?.string() ?: ""
                response.close()
                if (code !in 200..299) {
                    Log.w(TAG, "token exchange failed: HTTP $code ${sanitizeBody(body)}")
                    return@withLock null
                }
                val parsed = TokenResponse.parse(JSONObject(body), System.currentTimeMillis())
                if (parsed == null) {
                    Log.w(TAG, "token exchange response without access_token")
                    return@withLock null
                }
                val (token, expireAt) = parsed
                val blob = JSONObject().apply {
                    put("access_token", token)
                    put("expire_at", expireAt)
                    put("key_fp", fp)
                }
                saveOAuthString("tokens", blob.toString())
                Log.i(TAG, "token exchanged, valid ${(expireAt - System.currentTimeMillis()) / 1000}s")
                token
            } catch (e: Exception) {
                Log.w(TAG, "token exchange error: ${e.message}")
                null
            }
        }
    }
}
