package com.openminis.app.sandbox.offload

import android.content.Context
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * android-sh — run a command in the app's own Android shell (app uid, outside the sandbox).
 *
 * Not root: the command runs with exactly the app's privileges. It can reach the
 * phone's localhost services and, with All files access, /storage/emulated/0.
 *
 * Usage:
 *   android-sh 'cmd …'                 run via sh -c, merged stdout/stderr
 *   android-sh 'cmd' --json            JSON envelope {ok, data:{exit_code, output, …}}
 *   android-sh 'cmd' --timeout SEC     kill after SEC seconds (default 30, max 300)
 *   android-sh 'cmd' --cwd DIR         working directory
 *   android-sh --info                  uid, package, reachable paths
 */
class ShOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("json", "info"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)

        return try {
            if (args.hasFlag("info")) {
                return NativeOffloadResult(0, OffloadOutput.formatBody(info().toString(2), args) + "\n")
            }

            val command = args.positional.joinToString(" ").trim()
            if (command.isEmpty()) {
                return NativeOffloadResult(2, "android-sh: command required\n$HELP")
            }

            val timeoutSec = (args.get("timeout")?.toLongOrNull() ?: 30L).coerceIn(1L, 300L)
            val cwd = args.get("cwd")?.let { File(it) }?.takeIf { it.isDirectory }

            val pb = ProcessBuilder("sh", "-c", command).redirectErrorStream(true)
            cwd?.let { pb.directory(it) }
            // Keep the app's environment, but never leak our own secrets into children.
            pb.environment().remove("GITHUB_TOKEN")

            val started = System.currentTimeMillis()
            // [T-shell-stall-yes-head] SIGPIPE unblocked in the child; see SpawnSignalMask.
            val proc = com.openminis.app.sandbox.SpawnSignalMask.start(pb)
            val output = StringBuilder()
            val reader = proc.inputStream.bufferedReader()
            val pump = Thread {
                try {
                    val buf = CharArray(8192)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        if (output.length < MAX_OUTPUT) output.append(buf, 0, minOf(n, MAX_OUTPUT - output.length))
                    }
                } catch (_: Throwable) {
                    // stream closed on destroy — expected
                }
            }
            pump.isDaemon = true
            pump.start()

            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                pump.join(500)
                val body = JSONObject()
                    .put("error", "timeout")
                    .put("message", "command exceeded ${timeoutSec}s")
                    .put("output", output.toString())
                return NativeOffloadResult(124, OffloadOutput.formatBody(body.toString(), args) + "\n")
            }
            pump.join(1000)
            val exit = proc.exitValue()
            val elapsed = System.currentTimeMillis() - started
            val text = output.toString()

            if (args.hasFlag("json")) {
                val data = JSONObject()
                    .put("exit_code", exit)
                    .put("output", text)
                    .put("truncated", text.length >= MAX_OUTPUT)
                    .put("elapsed_ms", elapsed)
                val env = JSONObject().put("ok", exit == 0).put("data", data)
                if (exit != 0) env.put("error", JSONObject().put("code", "exit_$exit"))
                NativeOffloadResult(if (exit == 0) 0 else 1, OffloadOutput.formatBody(env.toString(2), args) + "\n")
            } else {
                NativeOffloadResult(if (exit == 0) 0 else 1, if (text.endsWith("\n")) text else text + "\n")
            }
        } catch (e: Throwable) {
            val body = JSONObject().put("error", "internal").put("message", e.message ?: "unknown")
            NativeOffloadResult(1, OffloadOutput.formatBody(body.toString(), args) + "\n")
        }
    }

    private fun info(): JSONObject {
        val ext = context.getExternalFilesDir(null)?.absolutePath ?: "unknown"
        return JSONObject()
            .put("uid", android.os.Process.myUid())
            .put("package", context.packageName)
            .put("shell", "sh -c (app uid, not root)")
            .put("app_files", context.filesDir.absolutePath)
            .put("app_external", ext)
            .put("sdcard_reachable", File("/storage/emulated/0").canRead())
    }

    private companion object {
        const val MAX_OUTPUT = 200_000

        val HELP = """
            android-sh — run a command in the phone's own Android shell (app uid).

            Usage:
              android-sh 'cmd …' [--json] [--timeout SEC] [--cwd DIR]
              android-sh --info

            Notes:
              - Not root. Same privileges as the app.
              - stdout and stderr are merged; output capped at 200000 chars.
              - Default timeout 30s, max 300s; on timeout exit code is 124.
        """.trimIndent()
    }
}
