package com.openminis.app.files

import android.content.Context
import com.openminis.app.embed.EmbeddingEngine
import com.openminis.app.sandbox.SessionMounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeps the index warm without cooking the phone: one batch per pass, a pause
 * between batches, and only files whose content hash changed.
 */
class FileIndexer(private val ctx: Context, private val index: FileSearchIndex) {

    /** Indexes up to [batch] changed files. Returns how many were re-indexed. */
    suspend fun pass(engine: EmbeddingEngine?, sessionId: String?, batch: Int = 40): Int =
        withContext(Dispatchers.IO) {
            var done = 0
            for (file in candidates(sessionId)) {
                if (done >= batch) break
                val scope = scopeOf(file) ?: continue
                if (index.indexFile(file, scope, engine)) done++
            }
            done
        }

    private fun candidates(sessionId: String?): List<File> {
        val roots = mutableListOf<File>()
        val sessionsRoot = File(ctx.filesDir, "minis-sessions")
        if (sessionId != null) {
            SessionMounts.SESSION_SUBDIRS.forEach { roots += SessionMounts.sessionDir(ctx.filesDir, sessionId, it) }
        } else {
            sessionsRoot.listFiles()?.forEach { s ->
                SessionMounts.SESSION_SUBDIRS.forEach { roots += File(s, it) }
            }
        }
        val global = File(ctx.filesDir, "minis-global")
        listOf("shared", "memory", "skills").forEach { roots += File(global, it) }
        return roots.filter { it.isDirectory }
            .flatMap { it.walkTopDown().filter { f -> f.isFile && f.length() <= 2_000_000L }.toList() }
            .sortedByDescending { it.lastModified() }
    }

    private fun scopeOf(file: File): String? {
        val rel = file.absolutePath
        val marker = "/minis-sessions/"
        val i = rel.indexOf(marker)
        if (i >= 0) {
            val rest = rel.substring(i + marker.length)
            return rest.substringBefore('/')
        }
        return if (rel.contains("/minis-global/")) "global" else null
    }
}
