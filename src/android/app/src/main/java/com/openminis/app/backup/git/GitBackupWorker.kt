package com.openminis.app.backup.git

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Lucia wave 6: the nightly copy nobody has to remember.
 *
 * Runs once a day when the device has network AND is charging — the system
 * picks the window, so this never wakes the phone at 3am to push a diff.
 * What it pushes: the personality folders and the newest `.minisbak` package
 * produced by the existing export flow. Package creation stays where it is;
 * this worker only moves bytes and keeps a manifest.
 *
 * Token comes from the app-level GITHUB_TOKEN env var (encrypted env store) —
 * never from plain prefs and never from a file that is itself backed up.
 */
class GitBackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ENABLED, false)) return Result.success()
        val token = resolveToken(applicationContext)
        val slug = prefs.getString(KEY_REPO, null).orEmpty()
        if (token.isBlank() || !slug.contains('/')) return Result.success()

        val (owner, repo) = slug.split('/', limit = 2)
        val branch = prefs.getString(KEY_BRANCH, "main") ?: "main"
        val dest = GitHubDestination(owner, repo, branch, token)

        val manifestFile = File(applicationContext.filesDir, "lucia-backup-manifest.json")
        val manifest = GitHubDestination.Manifest.parse(
            runCatching { manifestFile.readText() }.getOrNull()
        )

        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
            .format(java.util.Date())
        val message = "Lucia backup $stamp"

        var pushed = 0
        var skipped = 0
        val problems = mutableListOf<String>()

        // Lucia 08.12: снимок состояния, который НЕ лежит в папках личности.
        // Задачи расписания живут в SharedPreferences, скрипты песочницы — в
        // rootfs, и при переезде на новую сборку то и другое терялось молча.
        runCatching { snapshotState(applicationContext) }
            .onFailure { problems += "state:${it.message}" }

        for ((local, remotePrefix) in sources(applicationContext)) {
            if (!local.exists()) continue
            local.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(local).path.replace(File.separatorChar, '/')
                if (rel.startsWith(".") || rel.contains("/.")) return@forEach
                val r = dest.push(f, "$remotePrefix/$rel", manifest, message, encrypted = f.name.endsWith(".minisbak"))
                when {
                    r.error != null -> problems += "${r.path}:${r.error}"
                    r.skipped -> skipped++
                    else -> pushed++
                }
            }
        }

        runCatching { manifestFile.writeText(manifest.toJson()) }
        prefs.edit()
            .putLong(KEY_LAST_RUN, System.currentTimeMillis())
            .putString(KEY_LAST_REPORT, "pushed=$pushed skipped=$skipped problems=${problems.size}")
            .apply()

        // A refused secret or an oversized file is a permanent condition, not a
        // transient one: retrying every 30 minutes would only burn quota.
        return Result.success()
    }

    private fun sources(ctx: Context): List<Pair<File, String>> {
        val global = File(ctx.filesDir, "minis-global")
        return listOf(
            File(global, "memory") to "memory",
            File(global, "shared") to "shared",
            File(global, "skills") to "skills",
            File(global, "state") to "state",
            File(ctx.filesDir, "backups") to "packages",
        )
    }

    /**
     * Lucia 08.12: всё, что не является файлом личности, но без чего переезд
     * на новую сборку оказывается потерей.
     *
     * 1. `state/scheduled-tasks.json` — расписание. Оно живёт в SharedPreferences
     *    (`minis_scheduled_tasks_prefs`), штатный экспорт его не покрывает, и
     *    после установки новой сборки задач не оставалось вовсе.
     * 2. `state/sandbox-scripts/` — *.sh и *.py из /root песочницы. Rootfs
     *    приезжает пустым, а ритуалы (бэкап, окно, внешнее, поток) — это скрипты,
     *    которые никто не считал данными.
     *
     * Обе части восстанавливаются вручную: задачи — `minis-scheduled create`,
     * скрипты — копированием обратно в /root. Автоматический импорт — следующий
     * шаг волны 6 (экран восстановления).
     */
    private fun snapshotState(ctx: Context) {
        val global = File(ctx.filesDir, "minis-global")
        val state = File(global, "state").apply { mkdirs() }

        val tasks = com.openminis.app.scheduled.ScheduledTaskStore(ctx).all()
        val arr = org.json.JSONArray()
        tasks.forEach { arr.put(it.toJson()) }
        File(state, "scheduled-tasks.json").writeText(arr.toString(2))

        // [T-frontier-boost] Настройки буста промпта: артефакт + хэш базы +
        // флаг ручной правки + версия правил. Per-model promptMode отдельно
        // не снимается — он едет в категории Providers (overrides.promptMode
        // в экспортном JSON ProviderRepository). Восстановление: записать
        // text/hash/override обратно в prefs lucia_ui (boost_text,
        // boost_base_hash, boost_manual_override) — либо просто перегенерировать
        // на новой сборке, детерминированный boost(base) даст тот же текст.
        runCatching {
            val ui = ctx.getSharedPreferences("lucia_ui", Context.MODE_PRIVATE)
            val boost = org.json.JSONObject()
            boost.put("rulesVersion", com.openminis.app.agent.PromptBoost.RULES_VERSION)
            boost.put("baseHash", ui.getString("boost_base_hash", "") ?: "")
            boost.put("manualOverride", ui.getBoolean("boost_manual_override", false))
            boost.put("text", ui.getString("boost_text", "") ?: "")
            File(state, "prompt-boost.json").writeText(boost.toString(2))
        }

        val scriptsDir = File(state, "sandbox-scripts").apply { mkdirs() }
        val root = File(File(ctx.filesDir, "alpine-rootfs"), "root")
        if (root.isDirectory) {
            root.listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".sh") || it.name.endsWith(".py")) }
                ?.filter { it.length() <= 256 * 1024 }
                ?.forEach { f -> runCatching { f.copyTo(File(scriptsDir, f.name), overwrite = true) } }
        }
    }

    companion object {
        const val PREFS = "lucia_backup"
        const val KEY_ENABLED = "enabled"
        const val KEY_REPO = "repo"
        const val KEY_BRANCH = "branch"
        const val KEY_LAST_RUN = "lastRunMs"
        const val KEY_LAST_REPORT = "lastReport"
        private const val WORK_NAME = "lucia-git-backup"

        /**
         * Lucia B2: single token source for the worker and [com.openminis.app.backup.StateRestore].
         * The old plain-prefs `token` key had NO writer anywhere in the app
         * (config exposes only enabled/repo/branch), so reading it was a dead
         * end. The real secret is the app-level GITHUB_TOKEN env var stored in
         * the encrypted env store — the same one the sandbox backup script
         * uses. Read inside the app process, never logged, never persisted.
         */
        fun resolveToken(ctx: Context): String = runCatching {
            com.openminis.app.data.repository.EnvVarRepository(ctx).allAsDict()["GITHUB_TOKEN"]
        }.getOrNull().orEmpty()

        fun schedule(ctx: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (!enabled) { wm.cancelUniqueWork(WORK_NAME); return }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresCharging(true)
                .build()
            val req = PeriodicWorkRequestBuilder<GitBackupWorker>(1, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
