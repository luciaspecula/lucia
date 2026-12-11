package com.openminis.app.data

import android.content.Context
import com.openminis.app.data.repository.EnvVarRepository
import com.openminis.app.network.NetworkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

// [T-opencode-go-quota] Read-only client for OpenCode Go's usage endpoint.
//
// Contract (observed shape): {usage:{rolling,weekly,monthly:{status,percent,resetsAt}}}.
// Every window carries the same fields, so one data class serves all three.
//
// Safety rules:
// - The key lives in EnvVarRepository under OPENCODE_GO_KEY and is only ever
//   sent to the fixed HTTPS host opencode.ai.
// - Nothing about the credential is logged; failures return null quietly so
//   the caller shows "quota unavailable" instead of crashing.

data class OpenCodeWindow(
    val status: String,
    val percent: Int,
    /** Epoch millis, or null when the vendor omitted / malformed resetsAt. */
    val resetsAtMs: Long?,
) {
    /** Soft warning only: the caller colours the row, nothing is blocked. */
    val isWarning: Boolean get() = percent >= 90 || status != "ok"
}

data class OpenCodeUsage(
    val rolling: OpenCodeWindow,
    val weekly: OpenCodeWindow,
    val monthly: OpenCodeWindow,
)

@Serializable
private class WindowDto {
    val status: String? = null
    val percent: Int? = null
    @SerialName("resetsAt") val resetsAt: String? = null
}

@Serializable
private class UsageDto {
    val rolling: WindowDto? = null
    val weekly: WindowDto? = null
    val monthly: WindowDto? = null
}

@Serializable
private class RootDto {
    val usage: UsageDto? = null
}

object OpenCodeUsageClient {

    private const val TAG = "OpenCodeUsage"
    private const val URL = "https://opencode.ai/inference/go/v1/usage"
    private const val KEY_VAR = "OPENCODE_GO_KEY"
    private const val TIMEOUT_MS = 15_000L

    private val json = Json { ignoreUnknownKeys = true }
    private val client by lazy {
        NetworkHttp.newClient(
            connectTimeoutMs = TIMEOUT_MS,
            readTimeoutMs = TIMEOUT_MS,
            writeTimeoutMs = TIMEOUT_MS,
            callTimeoutMs = TIMEOUT_MS,
        )
    }

    /** True when an enabled OPENCODE_GO_KEY with a non-blank value exists. */
    fun hasKey(context: Context): Boolean = !readKey(context).isNullOrBlank()

    /**
     * Fetches the three quota windows off the main thread.
     * Returns null when the key is missing, the network fails, or the body is
     * not the expected shape. Never throws, never logs the credential.
     */
    suspend fun fetch(context: Context): OpenCodeUsage? = withContext(Dispatchers.IO) {
        val key = readKey(context)
        if (key.isNullOrBlank()) return@withContext null
        try {
            val request = Request.Builder()
                .url(URL)
                .header("Authorization", "Bearer $key")
                .header("User-Agent", "lucia-agent/1.0")
                .get()
                .build()
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                parse(body)
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            // Quiet by design: CancellationException included — a cancelled
            // caller simply stops waiting on this null.
            null
        }
    }

    /** Parses the response body; exposed for unit tests. Returns null on any defect. */
    fun parse(body: String): OpenCodeUsage? {
        val root = try {
            json.decodeFromString(RootDto.serializer(), body)
        } catch (e: SerializationException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null
        }
        val usage = root.usage ?: return null
        return OpenCodeUsage(
            rolling = usage.rolling?.toWindow() ?: return null,
            weekly = usage.weekly?.toWindow() ?: return null,
            monthly = usage.monthly?.toWindow() ?: return null,
        )
    }

    private fun WindowDto.toWindow(): OpenCodeWindow? {
        // A window without a percent says nothing useful; treat the whole response as unusable.
        val p = percent ?: return null
        return OpenCodeWindow(
            status = status ?: "unknown",
            percent = p,
            resetsAtMs = parseResetsAt(resetsAt),
        )
    }

    /**
     * resetsAt: ISO-8601 instant, e.g. "2026-12-11T14:00:00.000Z" (an
     * offset form like "+03:00" is accepted too). Parsed to epoch millis
     * with java.time; a number is read as epoch millis, anything else → null.
     */
    fun parseResetsAt(raw: String?): Long? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        s.toLongOrNull()?.let { return it }
        return try {
            OffsetDateTime.parse(s).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            try {
                Instant.parse(s).toEpochMilli()
            } catch (e: DateTimeParseException) {
                null
            }
        }
    }

    private fun readKey(context: Context): String? =
        EnvVarRepository(context.applicationContext).allAsDict()[KEY_VAR]
}
