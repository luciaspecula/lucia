package com.openminis.app.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [E-credential-separation] политика выдачи env: субагент видит только белый список. */
class EnvPolicyTest {

    private val env = mapOf(
        "GITHUB_TOKEN" to "gh-123",
        "MAC_SSH_PASSWORD" to "pw",
        "OPENCODE_GO_KEY" to "oc-123",
        "LUCIAIMAPPASS" to "app-pass",
        "SIMPLEPASS" to "simple",
        "PATH" to "/usr/bin",
    )

    @Test
    fun `secret names are recognised by hint`() {
        assertTrue(EnvPolicy.isSecretName("GITHUB_TOKEN"))
        assertTrue(EnvPolicy.isSecretName("OPENCODE_GO_KEY"))
        assertTrue(EnvPolicy.isSecretName("MAC_SSH_PASSWORD"))
        assertTrue(EnvPolicy.isSecretName("SOME_SECRET"))
        assertFalse(EnvPolicy.isSecretName("PATH"))
        assertFalse(EnvPolicy.isSecretName("HOME"))
    }

    @Test
    fun `the main agent gets all env as before`() {
        assertEquals(env, EnvPolicy.forSession(env, subagent = false))
    }

    @Test
    fun `a subagent gets only the allowlist`() {
        val got = EnvPolicy.forSession(env, subagent = true)
        assertEquals(setOf("MAC_SSH_PASSWORD", "GITHUB_TOKEN"), got.keys)
        assertFalse("OPENCODE_GO_KEY не виден субагенту", got.containsKey("OPENCODE_GO_KEY"))
    }

    @Test
    fun `a subagent without allowlist keys gets nothing`() {
        val got = EnvPolicy.forSession(mapOf("OPENCODE_GO_KEY" to "x", "PATH" to "/bin"), subagent = true)
        assertTrue(got.isEmpty())
    }
}
