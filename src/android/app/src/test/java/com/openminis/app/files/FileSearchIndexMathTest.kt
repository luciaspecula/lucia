package com.openminis.app.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Vector maths of the file search index (companion functions only, no database). */
class FileSearchIndexMathTest {

    private fun rnd(seed: Long, n: Int): FloatArray {
        var x = seed
        return FloatArray(n) {
            x = x * 6364136223846793005L + 1442695040888963407L
            ((x ushr 33).toInt() % 2001 - 1000) / 1000f
        }
    }

    private fun refCosine(a: FloatArray, b: FloatArray): Double {
        var d = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0.0 || nb == 0.0) 0.0 else d / (sqrt(na) * sqrt(nb))
    }

    @Test
    fun `cosineNormed equals the textbook cosine on arbitrary vectors`() {
        for (seed in 1L..20L) {
            val a = rnd(seed, 16)
            val b = rnd(seed * 7 + 1, 16)
            assertEquals(refCosine(a, b), FileSearchIndex.cosineNormed(a, FileSearchIndex.norm(a), b), 1e-9)
        }
    }

    @Test
    fun `cosineNormed equals cosine when the norm is computed by the caller`() {
        for (seed in 100L..120L) {
            val a = rnd(seed, 8)
            val b = rnd(seed * 3, 8)
            assertEquals(FileSearchIndex.cosine(a, b), FileSearchIndex.cosineNormed(a, FileSearchIndex.norm(a), b), 0.0)
        }
    }

    @Test
    fun `one query norm is reused for many chunks with no drift`() {
        val q = rnd(42L, 32)
        val qNorm = FileSearchIndex.norm(q) // computed exactly once
        for (seed in 1L..50L) {
            val chunk = rnd(seed * 11, 32)
            assertEquals(refCosine(q, chunk), FileSearchIndex.cosineNormed(q, qNorm, chunk), 1e-9)
        }
    }

    @Test
    fun `already L2-normalised vectors give the plain dot product`() {
        val a = floatArrayOf(0.6f, 0.8f)
        val b = floatArrayOf(1f, 0f)
        assertEquals(0.6, FileSearchIndex.cosineNormed(a, FileSearchIndex.norm(a), b), 1e-6)
        assertEquals(0.6, FileSearchIndex.cosine(a, b), 1e-6)
    }

    @Test
    fun `parallel vectors give 1 and opposite give -1`() {
        val a = floatArrayOf(1f, 2f, 3f)
        assertEquals(1.0, FileSearchIndex.cosine(a, floatArrayOf(2f, 4f, 6f)), 1e-9)
        assertEquals(-1.0, FileSearchIndex.cosine(a, floatArrayOf(-1f, -2f, -3f)), 1e-9)
        assertEquals(0.0, FileSearchIndex.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-9)
    }

    @Test
    fun `vectors of different length or a zero vector give zero similarity`() {
        assertEquals(0.0, FileSearchIndex.cosine(floatArrayOf(1f, 2f), floatArrayOf(1f, 2f, 3f)), 0.0)
        assertEquals(0.0, FileSearchIndex.cosineNormed(floatArrayOf(1f, 1f), sqrt(2.0), FloatArray(2)), 0.0)
        assertEquals(0.0, FileSearchIndex.cosineNormed(FloatArray(2), 0.0, floatArrayOf(1f, 1f)), 0.0)
        assertEquals(0.0, FileSearchIndex.cosineNormed(floatArrayOf(1f, 1f), 0.0, floatArrayOf(1f, 1f)), 0.0)
    }

    @Test
    fun `norm is the L2 length`() {
        assertEquals(sqrt(14.0), FileSearchIndex.norm(floatArrayOf(1f, 2f, 3f)), 1e-6)
        assertEquals(0.0, FileSearchIndex.norm(FloatArray(4)), 0.0)
    }

    @Test
    fun `blob round trip is little-endian float32`() {
        val v = floatArrayOf(0.5f, -2.25f, 1e-9f, 3f)
        assertArrayEquals(v, FileSearchIndex.fromBlob(FileSearchIndex.toBlob(v)), 0f)
        assertEquals(16, FileSearchIndex.toBlob(v).size)

        val one = FileSearchIndex.toBlob(floatArrayOf(1.0f))
        assertEquals(0x3F80_0000, ByteBuffer.wrap(one).order(ByteOrder.LITTLE_ENDIAN).getInt(0))
    }

    @Test
    fun `sha256 of a string matches the known digest`() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            FileSearchIndex.sha256(""),
        )
        assertEquals(64, FileSearchIndex.sha256("lucia").length)
    }
}
