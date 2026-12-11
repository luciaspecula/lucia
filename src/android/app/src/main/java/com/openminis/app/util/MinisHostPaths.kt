package com.openminis.app.util

import android.content.Context
import java.io.File

/**
 * [T-lucia-minis-paths] App-side resolution of the Linux paths that exist only
 * INSIDE the PRoot sandbox.
 *
 * `/var/minis/{memory,skills,shared,mcp-servers}` are bind mounts of
 * `filesDir/minis-global/<subdir>` (see PRootKernel.registerGlobalBindMounts).
 * From the app process those Linux paths do not exist at all, so plain
 * java.io on them fails — and every caller wraps the write in runCatching, so
 * it fails SILENTLY. That is how the Potok tech log stayed empty and the
 * dream pass lost all of its writes while looking healthy.
 *
 * Rule: anything the app process itself writes must go through [resolve].
 * Code running inside the sandbox (shell, file tools) uses the Linux path.
 */
object MinisHostPaths {

    private const val PREFIX = "/var/minis/"
    private val GLOBAL_SUBDIRS = setOf("memory", "skills", "shared", "mcp-servers")

    /** "/var/minis/shared/lyusya/potok" → filesDir/minis-global/shared/lyusya/potok */
    fun resolve(context: Context, linuxPath: String): File {
        val path = linuxPath.trim()
        if (!path.startsWith(PREFIX)) return File(path)
        val rest = path.removePrefix(PREFIX)
        val sub = rest.substringBefore('/')
        if (sub !in GLOBAL_SUBDIRS) return File(path)
        val base = File(File(context.applicationContext.filesDir, "minis-global"), sub)
        val tail = rest.substringAfter('/', "")
        return if (tail.isEmpty()) base else File(base, tail)
    }
}
