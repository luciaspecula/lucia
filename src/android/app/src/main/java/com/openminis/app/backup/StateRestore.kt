package com.openminis.app.backup

import android.content.Context
import com.openminis.app.backup.git.GitBackupWorker
import com.openminis.app.backup.git.GitHubDestination
import com.openminis.app.scheduled.ScheduledTask
import com.openminis.app.scheduled.ScheduledTaskManager
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lucia B7 (09.12): the other half of the 08.12 state snapshot.
 *
 * GitBackupWorker pushes `state/scheduled-tasks.json` and `state/sandbox-scripts/`
 * to the backup repo; until now restoring them was manual (minis-scheduled create
 * one by one, cp scripts into /root). This pulls them back and imports:
 *
 *  - tasks  → ScheduledTaskManager.create (upsert + alarm registration),
 *             SKIPPING ids that already exist — a live schedule is never
 *             clobbered by an older snapshot;
 *  - scripts → alpine-rootfs/root, SKIPPING names that already exist — a
 *             locally modified ritual is never overwritten.
 *
 * The merge policy makes the import idempotent: pressing it twice changes
 * nothing the second time. Blocking — call on Dispatchers.IO.
 */
object StateRestore {

    data class Report(
        val tasksImported: Int,
        val tasksSkipped: Int,
        val scriptsCopied: Int,
        val scriptsSkipped: Int,
        val errors: List<String>,
    ) {
        fun summary(): String = buildString {
            append("Задачи: +$tasksImported")
            if (tasksSkipped > 0) append(" (пропущено $tasksSkipped — уже есть)")
            append("; скрипты: +$scriptsCopied")
            if (scriptsSkipped > 0) append(" (пропущено $scriptsSkipped — уже есть)")
            if (errors.isNotEmpty()) append("; ошибки: ${errors.joinToString("; ")}")
        }
    }

    /** True when the git backup has a repo + token configured. */
    fun isConfigured(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(GitBackupWorker.PREFS, Context.MODE_PRIVATE)
        val slug = p.getString(GitBackupWorker.KEY_REPO, null).orEmpty()
        return slug.contains('/') && resolveToken(ctx, p).isNotBlank()
    }

    /**
     * [T-lucia-state-restore-env] Token resolution: Worker prefs first, then
     * the app-level GITHUB_TOKEN env var. Our nightly backup runs from the
     * sandbox script with that env var, not from GitBackupWorker prefs —
     * without this fallback the restore button sat disabled on the very
     * installation that needed it (found in the 10.12 device verification).
     * The value is read inside the app process and never logged.
     */
    private fun resolveToken(ctx: Context, p: android.content.SharedPreferences): String {
        val prefsToken = p.getString(GitBackupWorker.KEY_TOKEN, null).orEmpty()
        if (prefsToken.isNotBlank()) return prefsToken
        return runCatching {
            com.openminis.app.data.repository.EnvVarRepository(ctx).allAsDict()["GITHUB_TOKEN"]
        }.getOrNull().orEmpty()
    }

    fun fetchAndImport(ctx: Context): Report {
        val p = ctx.getSharedPreferences(GitBackupWorker.PREFS, Context.MODE_PRIVATE)
        val slug = p.getString(GitBackupWorker.KEY_REPO, null).orEmpty()
        val token = resolveToken(ctx, p)
        val branch = p.getString(GitBackupWorker.KEY_BRANCH, "main") ?: "main"
        if (!slug.contains('/') || token.isBlank()) {
            return Report(0, 0, 0, 0, listOf("git-бэкап не настроен (lucia.backup.repo / token)"))
        }
        val (owner, repo) = slug.split('/', limit = 2)
        val client = GitHubDestination.defaultClient()
        val errors = mutableListOf<String>()

        val staging = File(ctx.cacheDir, "state-restore").apply { mkdirs() }
        val tasksFile = File(staging, "scheduled-tasks.json")
        val scriptsDir = File(staging, "sandbox-scripts").apply { mkdirs() }

        // 1. scheduled-tasks.json (raw content via the contents API)
        runCatching {
            val bytes = fetchRaw(client, owner, repo, branch, token, "state/scheduled-tasks.json")
            tasksFile.writeBytes(bytes)
        }.onFailure { errors += "tasks: ${it.message}" }

        // 2. sandbox-scripts/ listing, then each .sh/.py (≤256 KB, same cap as the snapshot)
        runCatching {
            val listing = fetchJson(client, owner, repo, branch, token, "state/sandbox-scripts")
            for (i in 0 until listing.length()) {
                val e = listing.getJSONObject(i)
                val name = e.optString("name")
                if (e.optString("type") != "file") continue
                if (!(name.endsWith(".sh") || name.endsWith(".py"))) continue
                if (e.optLong("size", 0) > 256 * 1024) continue
                runCatching {
                    File(scriptsDir, name).writeBytes(
                        fetchRaw(client, owner, repo, branch, token, "state/sandbox-scripts/$name")
                    )
                }.onFailure { errors += "$name: ${it.message}" }
            }
        }.onFailure { errors += "scripts: ${it.message}" }

        return importFromDir(ctx, tasksFile, scriptsDir, errors)
    }

    /** Import already-staged files; split out so a future local-folder source
     *  (SAF picker, minis-global/state) reuses the exact same merge policy. */
    fun importFromDir(ctx: Context, tasksFile: File, scriptsDir: File, priorErrors: List<String> = emptyList()): Report {
        val errors = priorErrors.toMutableList()
        var tasksImported = 0
        var tasksSkipped = 0
        val manager = ScheduledTaskManager(ctx)
        val store = manager.store()
        if (tasksFile.isFile) {
            runCatching {
                // [T-lucia-state-restore-envelope] The snapshot writes the
                // minis-scheduled envelope {"tasks":[...]}, not a bare array.
                // Accept both shapes so the import doesn't die on JSONObject.
                val text = tasksFile.readText().trim()
                val arr = if (text.startsWith("[")) JSONArray(text)
                    else JSONObject(text).optJSONArray("tasks") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val t = runCatching { ScheduledTask.fromJson(arr.getJSONObject(i)) }.getOrNull()
                    if (t == null) { errors += "task[$i]: не разобралась"; continue }
                    if (store.get(t.id) != null) { tasksSkipped++; continue }
                    runCatching { manager.create(t) }
                        .onSuccess { tasksImported++ }
                        .onFailure { errors += "${t.label}: ${it.message}" }
                }
            }.onFailure { errors += "tasks parse: ${it.message?.take(160)}" }
        }

        var scriptsCopied = 0
        var scriptsSkipped = 0
        val root = File(File(ctx.filesDir, "alpine-rootfs"), "root")
        if (scriptsDir.isDirectory) {
            if (!root.isDirectory) {
                errors += "песочница ещё не развёрнута (alpine-rootfs/root нет) — скрипты не скопированы"
            } else {
                scriptsDir.listFiles()
                    ?.filter { it.isFile && (it.name.endsWith(".sh") || it.name.endsWith(".py")) }
                    ?.forEach { f ->
                        val dst = File(root, f.name)
                        if (dst.exists()) { scriptsSkipped++; return@forEach }
                        runCatching { f.copyTo(dst); dst.setExecutable(true) }
                            .onSuccess { scriptsCopied++ }
                            .onFailure { errors += "${f.name}: ${it.message}" }
                    }
            }
        }
        return Report(tasksImported, tasksSkipped, scriptsCopied, scriptsSkipped, errors)
    }

    private fun fetchRaw(
        client: okhttp3.OkHttpClient, owner: String, repo: String, branch: String, token: String, path: String,
    ): ByteArray {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/contents/$path?ref=$branch")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github.raw+json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} для $path")
            return resp.body?.bytes() ?: error("пустой ответ для $path")
        }
    }

    private fun fetchJson(
        client: okhttp3.OkHttpClient, owner: String, repo: String, branch: String, token: String, path: String,
    ): JSONArray {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/contents/$path?ref=$branch")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} для $path")
            return JSONArray(resp.body?.string().orEmpty())
        }
    }
}