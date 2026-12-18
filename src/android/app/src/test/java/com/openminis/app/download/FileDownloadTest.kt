package com.openminis.app.download

import java.io.File
import java.security.MessageDigest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-internal-downloads] Проверки общего загрузчика: Range, 416, sha256, размер. */
class FileDownloadTest {

    private var server: MockWebServer? = null
    private var tmpDir: File? = null
    private var requests = 0
    private var lastRange: String? = null

    @After
    fun tearDown() {
        runCatching { server?.shutdown() }
        tmpDir?.deleteRecursively()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun serve(bytes: ByteArray): String {
        val srv = MockWebServer()
        srv.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests++
                val rng = request.getHeader("Range")
                lastRange = rng
                var start = 0
                var code = 200
                if (rng != null && rng.startsWith("bytes=")) {
                    start = rng.removePrefix("bytes=").substringBefore('-').toIntOrNull() ?: 0
                    if (start >= bytes.size) return MockResponse().setResponseCode(416)
                    code = 206
                }
                val len = bytes.size - start
                return MockResponse()
                    .setResponseCode(code)
                    .setHeader("Content-Length", len.toString())
                    .setBody(Buffer().write(bytes, start, len))
            }
        }
        srv.start()
        server = srv
        return srv.url("/file").toString()
    }

    private fun spec(url: String, dest: File, bytes: ByteArray? = null, sha: Boolean = true, resume: Boolean = true) =
        FileDownload.Spec(
            url = url,
            dest = dest,
            expectedBytes = bytes?.size?.toLong(),
            expectedSha256 = if (sha && bytes != null) sha256(bytes) else null,
            resume = resume,
            maxAttempts = 3,
            clientFactory = { OkHttpClient.Builder().retryOnConnectionFailure(false).build() },
        )

    private fun tempFile(name: String): File =
        File(File(System.getProperty("java.io.tmpdir"), "fd-test-${System.nanoTime()}").apply { mkdirs(); tmpDir = this }, name)

    @Test
    fun `downloads a file and verifies sha`() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val url = serve(bytes)
        val dest = tempFile("model.bin")
        assertNull(FileDownload.fetch(spec(url, dest, bytes)))
        assertEquals(bytes.size.toLong(), dest.length())
        assertTrue(bytes.contentEquals(dest.readBytes()))
        assertTrue(!FileDownload.partOf(dest).exists())
    }

    @Test
    fun `resumes from an existing part with Range`() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val url = serve(bytes)
        val dest = tempFile("resume.bin")
        val part = FileDownload.partOf(dest)
        part.writeBytes(bytes.copyOfRange(0, 50_000))
        assertNull(FileDownload.fetch(spec(url, dest, bytes)))
        assertNotNull(lastRange)
        assertEquals("bytes=50000-", lastRange)
        assertTrue(bytes.contentEquals(dest.readBytes()))
    }

    @Test
    fun `an oversized part gets 416 and is restarted from zero`() {
        val bytes = ByteArray(100_000) { (it % 251).toByte() }
        val url = serve(bytes)
        val dest = tempFile("oversize.bin")
        // .part длиннее файла — как было с CMF (397 МБ против 327.5)
        FileDownload.partOf(dest).writeBytes(ByteArray(150_000))
        assertNull(FileDownload.fetch(spec(url, dest, bytes)))
        assertTrue(bytes.contentEquals(dest.readBytes()))
    }

    @Test
    fun `a sha mismatch fails and deletes the part`() {
        val bytes = ByteArray(50_000) { (it % 251).toByte() }
        val url = serve(bytes)
        val dest = tempFile("badsha.bin")
        val s = spec(url, dest, bytes).copy(expectedSha256 = "00".repeat(32))
        val err = FileDownload.fetch(s)
        assertNotNull(err)
        assertTrue(err!!.contains("sha256"))
        assertTrue(!FileDownload.partOf(dest).exists())
        assertTrue(!dest.exists())
    }

    @Test
    fun `an already complete file is not downloaded again`() {
        val bytes = ByteArray(1000) { 7 }
        val url = serve(bytes)
        val dest = tempFile("done.bin")
        dest.writeBytes(bytes)
        val before = requests
        assertNull(FileDownload.fetch(spec(url, dest, bytes)))
        assertEquals(before, requests)
    }
}
