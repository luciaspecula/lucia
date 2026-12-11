package com.openminis.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Key: Value" editor for per-model custom headers. */
class ModelHeaderParsingTest {

    @Test
    fun `blank input yields null so nothing is sent`() {
        assertNull(parseHeaderLines(""))
        assertNull(parseHeaderLines("   \n\t\n"))
        assertNull(parseHeaderLines("# only a comment"))
    }

    @Test
    fun `simple pairs parse in order`() {
        val map = parseHeaderLines("X-Title: Lucia\nX-Api-Version: 2")
        assertEquals(listOf("X-Title", "X-Api-Version"), map!!.keys.toList())
        assertEquals("Lucia", map["X-Title"])
        assertEquals("2", map["X-Api-Version"])
    }

    @Test
    fun `values may contain colons and are trimmed`() {
        val map = parseHeaderLines("  Referer :  https://example.com:8443/x  ")
        assertEquals("https://example.com:8443/x", map!!["Referer"])
    }

    @Test
    fun `comments blank lines and malformed rows are skipped`() {
        val map = parseHeaderLines(
            """
            # session routing
            X-One: 1

            no-colon-here
            : empty-key
            X-Empty:
            """.trimIndent(),
        )
        assertEquals(setOf("X-One"), map!!.keys)
    }

    @Test
    fun `later duplicate wins`() {
        assertEquals("b", parseHeaderLines("X-Dup: a\nX-Dup: b")!!["X-Dup"])
    }

    @Test
    fun `text rendering round-trips`() {
        val source = linkedMapOf("X-A" to "1", "X-B" to "two:three")
        assertEquals(source, parseHeaderLines(headersToText(source)))
        assertEquals("", headersToText(null))
        assertEquals("", headersToText(emptyMap()))
    }
}
