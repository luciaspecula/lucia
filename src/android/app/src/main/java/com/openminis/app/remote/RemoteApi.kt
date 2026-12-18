package com.openminis.app.remote

import android.content.Context
import com.openminis.app.debug.DebugRPCHandler
import com.openminis.app.logging.AppLogger
import com.openminis.app.network.TailscaleNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * [T-remote-client] Денис 18.12: внешний клиент (Mac/Windows) — интерфейс к
 * Люсе с компьютера.
 *
 * Слушает только 127.0.0.1:[LOCAL_PORT]; в tailnet его отдаёт форвардер
 * tsnet-ноды ([TailscaleNode.listenForward]): <tailnet IP>:TAILNET_PORT →
 * 127.0.0.1:LOCAL_PORT. По сети офиса/квартиры порт не виден вовсе.
 *
 * Протокол — тот же JSON-RPC 2.0, что у debug-сервера (переиспользуем
 * [DebugRPCHandler]), но:
 *  - токен обязателен ВСЕГДА (нет loopback-исключения: до сервера доходят
 *    только соединения от Go-форвардера, они все выглядят loopback);
 *  - разрешён только whitelist чат-методов — никакого shell/файлов.
 */
object RemoteApi {
    private const val TAG = "RemoteApi"
    const val LOCAL_PORT = 5322
    const val TAILNET_PORT = 8099
    private const val PREFS = "remote_api"
    private const val KEY_ENABLED = "enabled"
    private const val TOKEN_FILE = "remote_api_token"

    /** Что внешнему клиенту можно. Только чат. */
    val ALLOWED: Set<String> = setOf(
        "chat.sessions.list",
        "chat.sessions.get",
        "chat.messages.list",
        "chat.models.list",
        "chat.prompt",
        "chat.session.status",
        "chat.session.cancel",
        "chat.session.selectModel",
        "debug.appInfo",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptJob: Job? = null
    @Volatile private var handler: DebugRPCHandler? = null
    @Volatile private var appContext: Context? = null

    @Volatile var running: Boolean = false
        private set
    /** Адрес в tailnet (100.x.y.z:8099), который сообщил форвардер. */
    @Volatile var address: String? = null
        private set
    @Volatile var lastError: String? = null
        private set

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun token(context: Context): String {
        val f = java.io.File(context.filesDir, TOKEN_FILE)
        if (f.exists()) {
            val t = runCatching { f.readText().trim() }.getOrDefault("")
            if (t.isNotEmpty()) return t
        }
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val t = bytes.joinToString("") { "%02x".format(it) }
        runCatching { f.writeText(t) }
        return t
    }

    @Synchronized
    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
        if (on) start(context) else stop()
    }

    @Synchronized
    fun start(context: Context) {
        lastError = null
        if (serverSocket == null) {
            try {
                val ss = ServerSocket(LOCAL_PORT, 16, InetAddress.getByName("127.0.0.1"))
                serverSocket = ss
                appContext = context.applicationContext
                handler = DebugRPCHandler(context.applicationContext)
                running = true
                acceptJob = scope.launch {
                    while (true) {
                        val client = try { ss.accept() } catch (e: Exception) {
                            if (serverSocket != null) AppLogger.warning(TAG, "accept: ${e.message}")
                            break
                        }
                        scope.launch { handleConnection(client) }
                    }
                }
                AppLogger.info(TAG, "listening 127.0.0.1:$LOCAL_PORT")
            } catch (e: Exception) {
                lastError = "HTTP: ${e.message}"
                AppLogger.error(TAG, "start failed: ${e.message}")
                return
            }
        }
        ensureForward()
    }

    /** Просит tsnet опубликовать порт в tailnet. Нода может быть ещё не поднята. */
    @Synchronized
    fun ensureForward() {
        try {
            val addr = TailscaleNode.listenForward(TAILNET_PORT, LOCAL_PORT)
            address = addr
            lastError = null
            AppLogger.info(TAG, "tailnet forward: $addr -> 127.0.0.1:$LOCAL_PORT")
        } catch (e: Exception) {
            address = null
            lastError = "Tailscale: ${TailscaleNode.redact(e.message ?: e.javaClass.simpleName)}"
            AppLogger.warning(TAG, "forward not ready: ${e.message}")
        }
    }

    @Synchronized
    fun stop() {
        runCatching { acceptJob?.cancel() }
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        handler = null
        running = false
        address = null
        runCatching { TailscaleNode.stopListenForward() }
        AppLogger.info(TAG, "stopped")
    }

    private fun handleConnection(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 30_000
                val input = s.getInputStream().buffered()
                val out = s.getOutputStream()
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ", limit = 3)
                val method = parts.getOrNull(0) ?: ""
                val path = parts.getOrNull(1)?.substringBefore('?') ?: "/"
                var contentLength = 0
                var providedToken: String? = null
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val lower = line.lowercase()
                    when {
                        lower.startsWith("content-length:") -> contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                        lower.startsWith("x-minis-token:") -> providedToken = line.substringAfter(":").trim()
                        lower.startsWith("authorization:") -> {
                            val v = line.substringAfter(":").trim()
                            if (v.lowercase().startsWith("bearer ")) providedToken = v.substring(7).trim()
                        }
                    }
                }
                val ctx = appContext
                val ok = providedToken != null && ctx != null && constantTimeEquals(providedToken, token(ctx))
                if (!ok) {
                    respond(out, 401, """{"jsonrpc":"2.0","error":{"code":-32000,"message":"Unauthorized"}}""")
                    return
                }
                if (method == "GET" && (path == "/status" || path == "/")) {
                    respond(out, 200, JSONObject().put("ok", true).put("app", "MinisApp").toString())
                    return
                }
                if (method != "POST") {
                    respond(out, 405, """{"jsonrpc":"2.0","error":{"code":-32600,"message":"Only POST accepted"}}""")
                    return
                }
                if (contentLength <= 0 || contentLength > 4 * 1024 * 1024) {
                    respond(out, 400, """{"jsonrpc":"2.0","error":{"code":-32700,"message":"Bad body size"}}""")
                    return
                }
                val body = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(body, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                val json = String(body, 0, read, Charsets.UTF_8)
                val rpcMethod = runCatching { JSONObject(json).optString("method", "") }.getOrDefault("")
                if (rpcMethod !in ALLOWED) {
                    val err = JSONObject().apply {
                        put("jsonrpc", "2.0")
                        put("id", runCatching { JSONObject(json).opt("id") }.getOrNull() ?: JSONObject.NULL)
                        put("error", JSONObject().put("code", -32601).put("message", "Method not allowed: $rpcMethod"))
                    }
                    respond(out, 200, err.toString())
                    return
                }
                val h = handler ?: return
                val response = runBlocking { h.handle(json) }
                respond(out, 200, response)
            } catch (e: Exception) {
                AppLogger.warning(TAG, "connection: ${e.message}")
            }
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val x = MessageDigest.getInstance("SHA-256").digest(a.toByteArray())
        val y = MessageDigest.getInstance("SHA-256").digest(b.toByteArray())
        var d = 0
        for (i in x.indices) d = d or (x[i].toInt() xor y[i].toInt())
        return d == 0
    }

    private fun readLine(input: java.io.InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) return sb.toString()
        }
    }

    private fun respond(out: java.io.OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }
}
