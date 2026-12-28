package com.openminis.app.auth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-gigachat-provider] Pure-logic coverage for the GigaChat client-credentials
 * token exchange: expires_at (Sber sends epoch millis), seconds-form fallback,
 * expires_in fallback and the Authorization-Key fingerprint that invalidates
 * a cached token when the user replaces the key.
 */
class GigaChatTokenTest {

    @Test
    fun `millisecond expires_at is kept absolute`() {
        val now = 1_700_000_000_000L
        val json = JSONObject("""{"access_token":"tok","expires_at":${now + 1_800_000}}""")
        val parsed = GigaChatOAuthManager.TokenResponse.parse(json, now)!!
        assertEquals("tok", parsed.first)
        assertEquals(now + 1_800_000, parsed.second)
    }

    @Test
    fun `small expires_at is treated as seconds`() {
        val now = 1_700_000_000_000L
        val json = JSONObject("""{"access_token":"tok","expires_at":1800}""")
        val parsed = GigaChatOAuthManager.TokenResponse.parse(json, now)!!
        assertEquals(now + 1_800_000, parsed.second)
    }

    @Test
    fun `expires_in is used when expires_at is absent`() {
        val now = 1_700_000_000_000L
        val json = JSONObject("""{"access_token":"tok","expires_in":1200}""")
        val parsed = GigaChatOAuthManager.TokenResponse.parse(json, now)!!
        assertEquals(now + 1_200_000, parsed.second)
    }

    @Test
    fun `both absent gives a conservative 25 minute lifetime`() {
        val now = 1_700_000_000_000L
        val json = JSONObject("""{"access_token":"tok"}""")
        val parsed = GigaChatOAuthManager.TokenResponse.parse(json, now)!!
        assertEquals(now + 25 * 60_000, parsed.second)
    }

    @Test
    fun `missing access_token is rejected`() {
        val now = 1_700_000_000_000L
        assertNull(GigaChatOAuthManager.TokenResponse.parse(JSONObject("""{"expires_at":1800}"""), now))
        assertNull(GigaChatOAuthManager.TokenResponse.parse(JSONObject("""{"access_token":""}"""), now))
    }

    @Test
    fun `key fingerprint is stable and changes with the key`() {
        val a = GigaChatOAuthManager.TokenResponse.fingerprint("MDEyMzQ1Njc4OWFiY2RlZg==")
        val b = GigaChatOAuthManager.TokenResponse.fingerprint("MDEyMzQ1Njc4OWFiY2RlZg==")
        val c = GigaChatOAuthManager.TokenResponse.fingerprint("YW5vdGhlci1rZXk=")
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertTrue(a.isNotEmpty())
    }
}
