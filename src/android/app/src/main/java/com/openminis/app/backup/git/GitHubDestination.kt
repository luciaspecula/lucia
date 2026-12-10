package com.openminis.app.backup.git

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Lucia wave 6: git as a backup destination.
 *
 * The app already knows how to build a `.minisbak` package (chats included)
 * and how to ship it through rclone. rclone cannot speak git, and git is where
 * a personality wants to live: history, diffs, an off-device copy anyone can
 * clone. This class is the missing transport — GitHub Contents API, one file
 * per request, incremental by SHA-256 manifest.
 *
 * Deliberate limits:
 *  - files over [MAX_FILE_BYTES] are refused (Contents API caps ~1 MB base64);
 *    large packages belong to rclone, not here;
 *  - text payloads pass [BackupSecretScanner]; encrypted blobs do not;
 *  - the token is never written to disk by this class.
 */
class GitHubDestination(
    private val owner: String,
    private val repo: String,
    private val branch: String,
    private val token: String,
    private val client: OkHttpClient = defaultClient(),
) {

    data class Result(val path: String, val skipped: Boolean, val sha: String?, val error: String? = null)

    /** path -> sha256 of last pushed content. Persisted by the caller. */
    class Manifest(private val map: MutableMap<String, String> = mutableMapOf()) {
        fun unchanged(path: String, sha: String): Boolean = map[path] == sha
        fun put(path: String, sha: String) { map[path] = sha }
        fun toJson(): String = JSONObject(map.toMap()).toString()
        companion object {
            fun parse(raw: String?): Manifest {
                if (raw.isNullOrBlank()) return Manifest()
                val obj = JSONObject(raw)
                val m = mutableMapOf<String, String>()
                for (k in obj.keys()) m[k] = obj.getString(k)
                return Manifest(m)
            }
        }
    }

    fun push(file: File, remotePath: String, manifest: Manifest, message: String, encrypted: Boolean): Result {
        if (!file.isFile) return Result(remotePath, true, null, "not_a_file")
        if (file.length() > MAX_FILE_BYTES) return Result(remotePath, true, null, "too_large_for_contents_api")

        val bytes = file.readBytes()
        val sha = sha256(bytes)
        if (manifest.unchanged(remotePath, sha)) return Result(remotePath, true, sha)

        if (!encrypted) {
            val text = runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
            if (text != null) {
                val hits = BackupSecretScanner.scanText(text)
                if (hits.isNotEmpty()) {
                    return Result(remotePath, true, null, "secret_detected:" + hits.joinToString(",") { it.pattern })
                }
            }
        }

        val existingSha = runCatching { currentSha(remotePath) }.getOrNull()
        val body = JSONObject().apply {
            put("message", message)
            put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
            put("branch", branch)
            if (existingSha != null) put("sha", existingSha)
        }
        val req = Request.Builder()
            .url("$API/repos/$owner/$repo/contents/$remotePath")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .put(body.toString().toRequestBody(JSON))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use Result(remotePath, false, null, "http_${resp.code}:${raw.take(160)}")
                }
                manifest.put(remotePath, sha)
                val newSha = runCatching { JSONObject(raw).getJSONObject("content").getString("sha") }.getOrNull()
                Result(remotePath, false, newSha)
            }
        }.getOrElse { Result(remotePath, false, null, it.message ?: "io_error") }
    }

    private fun currentSha(remotePath: String): String? {
        val req = Request.Builder()
            .url("$API/repos/$owner/$repo/contents/$remotePath?ref=$branch")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return runCatching { JSONObject(resp.body?.string().orEmpty()).getString("sha") }.getOrNull()
        }
    }

    companion object {
        private const val API = "https://api.github.com"
        private val JSON = "application/json".toMediaType()
        const val MAX_FILE_BYTES = 900_000L

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        // [Wave C2] Single construction point. GitHub auth stays per-request
        // (Bearer token header), so no interceptor is needed here.
        fun defaultClient(): OkHttpClient = com.openminis.app.network.NetworkHttp.newClient(
            connectTimeoutMs = 20_000, readTimeoutMs = 60_000,
        )
    }
}
