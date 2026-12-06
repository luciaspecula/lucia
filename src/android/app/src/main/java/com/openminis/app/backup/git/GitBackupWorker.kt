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
 * Token lives in prefs, never in a file that is itself backed up.
 */
class GitBackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ENABLED, false)) return Result.success()
        val token = prefs.getString(KEY_TOKEN, null).orEmpty()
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
            File(ctx.filesDir, "backups") to "packages",
        )
    }

    companion object {
        const val PREFS = "lucia_backup"
        const val KEY_ENABLED = "enabled"
        const val KEY_TOKEN = "token"
        const val KEY_REPO = "repo"
        const val KEY_BRANCH = "branch"
        const val KEY_LAST_RUN = "lastRunMs"
        const val KEY_LAST_REPORT = "lastReport"
        private const val WORK_NAME = "lucia-git-backup"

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
