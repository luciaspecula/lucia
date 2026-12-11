package com.openminis.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Secret masking of the error archive: what goes to disk must never carry a key. */
class ErrorArchiveMaskingTest {

    private fun masked(s: String) = ErrorArchive.mask(s)

    private fun assertSecretGone(secret: String, text: String) {
        val out = masked(text)
        assertFalse("'$secret' leaked in: $out", out.contains(secret))
        assertTrue("placeholder expected in: $out", out.contains("***"))
    }

    @Test
    fun `bearer token in an authorization header is masked`() {
        assertSecretGone("eyJhbGciOiJIUzI1NiJ9.payload-part.sig", "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload-part.sig")
        assertSecretGone("ZmFrZV9ub3RfaGV4X3Rva2Vu", "Authorization: Basic ZmFrZV9ub3RfaGV4X3Rva2Vu")
        assertSecretGone("qwertyuiop1234567", "request failed, bearer qwertyuiop1234567 rejected")
    }

    @Test
    fun `key-value style secrets are masked and the key name kept`() {
        val out = masked("api_key=NOTHEXVALUE_1234")
        assertFalse(out.contains("NOTHEXVALUE_1234"))
        assertTrue(out.contains("api_key=***"))
        assertSecretGone("s3cr3t-value-xyz", "Exception while saving, password: s3cr3t-value-xyz")
        assertSecretGone("refresh-value-not-here", "refresh_token=refresh-value-not-here")
        assertSecretGone("client-secret-value", "{\"client_secret\": \"client-secret-value\"}")
    }

    @Test
    fun `known token shapes are masked`() {
        assertSecretGone("sk-abcdefghijklmnop1234", "401 from provider: sk-abcdefghijklmnop1234")
        assertSecretGone("ghp_ABCDEFGHIJKLMNOPQRST", "git push failed with ghp_ABCDEFGHIJKLMNOPQRST")
        assertSecretGone("github_pat_ABCDEFGHIJKLMNOP", "auth error github_pat_ABCDEFGHIJKLMNOP here")
        assertSecretGone("xoxb-1234567890-abcdefgh", "slack error xoxb-1234567890-abcdefgh returned")
        assertSecretGone("AKIAABCDEFGHIJKL", "aws rejected AKIAABCDEFGHIJKL")
    }

    @Test
    fun `pem private key blocks are masked entirely`() {
        val pem = "-----BEGIN RSA PRIVATE KEY-----\nMIIBNotARealKeyLineThatIsLongEnough==\n-----END RSA PRIVATE KEY-----"
        val out = masked("unhandled exception:\n$pem\ndone")
        assertFalse(out.contains("MIIBNotARealKeyLineThatIsLongEnough=="))
        assertFalse(out.contains("BEGIN RSA"))
        assertEquals("unhandled exception:\n***\ndone", out)
        // Was a known gap: when the block was introduced by a "key:"-like word,
        // the key=value rule ate the "-----BEGIN …" header first and the PEM rule
        // no longer matched, leaving the body in clear text. Fixed by applying the
        // PEM rule before the rest — assert the whole block is now gone.
        val prefixed = "could not load key:\n$pem\ndone"
        val out2 = masked(prefixed)
        assertFalse(out2.contains("MIIBNotARealKeyLineThatIsLongEnough=="))
        assertFalse(out2.contains("BEGIN RSA"))
    }

    @Test
    fun `hex runs of 32 or more are masked, shorter ones are kept`() {
        val long = "0123456789abcdef0123456789abcdef"
        assertSecretGone(long, "digest mismatch: $long expected")
        assertSecretGone("deadBEEFdeadBEEFdeadBEEFdeadBEEF", "id deadBEEFdeadBEEFdeadBEEFdeadBEEF")
        assertEquals("short hash 0123456789abcd stays", masked("short hash 0123456789abcd stays"))
    }

    @Test
    fun `several secrets in one message are all masked`() {
        val out = masked("key one sk-abcdefghijklmnop1234 and two ghp_ABCDEFGHIJKLMNOPQRST end")
        assertFalse(out.contains("sk-abcdefghijklmnop1234"))
        assertFalse(out.contains("ghp_ABCDEFGHIJKLMNOPQRST"))
        assertEquals("key one *** and two *** end", out)
    }

    @Test
    fun `ordinary error text is not damaged`() {
        val plain = "java.net.ConnectException: Failed to connect to example.com/93.184.216.34:443 " +
            "after 5000 ms (/data/user/0/com.openminis.app/files/db)"
        assertEquals(plain, masked(plain))
        assertEquals("", masked(""))
    }

    @Test
    fun `words that merely contain key-like words are not masked`() {
        assertEquals("monkey=banana is fine", masked("monkey=banana is fine"))
        assertEquals("the keyword list is long", masked("the keyword list is long"))
        assertEquals("token count is 12", masked("token count is 12"))
    }

    @Test
    fun `signature is stable across different secrets and instances of the same error`() {
        val a = ErrorArchive.signature("java.io.IOException: 401 for sk-abcdefghijklmnop1234 at /a/b/c in 123 ms")
        val b = ErrorArchive.signature("java.io.IOException: 401 for sk-ZZZZZZZZZZZZZZZZ9999 at /x/y/z in 456 ms")
        assertEquals(a, b)
        assertTrue("exception type kept", a.startsWith("IOException:"))
        assertFalse(a.contains("sk-"))
    }

    @Test
    fun `source classification uses the category first`() {
        assertEquals("network", ErrorArchive.sourceFor("Net", "something broke"))
        assertEquals("tts", ErrorArchive.sourceFor("TextToSpeech", "engine died"))
        assertEquals("other", ErrorArchive.sourceFor("Whatever", "no keyword here"))
    }
}
