package com.openminis.app.files

import android.content.Context
import com.openminis.app.embed.EmbeddingEngine
import com.openminis.app.sandbox.SessionMounts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeps the index warm without cooking the phone: one batch per pass, a pause
 * between batches, and only files whose content hash changed.
 *
 * Wave D1: a pass no longer reads every candidate file. One cheap stat
 * snapshot (mtime+size per indexed path) lets unchanged files be skipped
 * without opening them; only new/changed files go through read → sha →
 * (incremental) re-embed. A process-wide mutex coalesces concurrent passes
 * (UI search + CLI + turn-edge triggers): they serialize, and every pass after
 * the first finds the stats already fresh, so a burst of edits costs one real
 * scan plus near-zero follow-ups instead of N full reads.
 */
class FileIndexer(private val ctx: Context, private val index: FileSearchIndex) {

    /** Indexes up to [batch] changed files. Returns how many were re-indexed. */
    suspend fun pass(engine: EmbeddingEngine?, sessionId: String?, batch: Int = 40): Int =
        withContext(Dispatchers.IO) {
            passMutex.withLock {
                val known = index.statSnapshot()
                var done = 0
                for (file in candidates(sessionId)) {
                    if (done >= batch) break
                    val st = known[file.absolutePath]
                    if (st != null && st.size >= 0 &&
                        st.mtime == file.lastModified() && st.size == file.length()
                    ) continue // unchanged: no read, no hash, no embed
                    val scope = scopeOf(file) ?: continue
                    if (index.indexFile(file, scope, engine)) done++
                }
                done
            }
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

    companion object {
        /** Serializes passes across all indexer instances in the process. */
        private val passMutex = Mutex()
    }
}