package com.openminis.app.sandbox.offload

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.openminis.app.offload.OffloadPermissionManager
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * android-storage — the user's shared storage, with the access level stated.
 *
 * Reading /sdcard from the app needs "All files access"; without it the tool
 * still works, but only where the app owns the file (its own media, Downloads
 * via MediaStore). The output always says which mode is active, so an agent
 * does not mistake an empty listing for an empty phone.
 *
 * Usage:
 *   android-storage                            access level and free space
 *   android-storage find [--name GLOB] [--ext a,b] [--root DIR] [--max N] [--days N]
 *   android-storage recent [--days N]
 *   android-storage read <path>
 */
class StorageOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), booleanFlags = setOf("json"))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)

        return when (val sub = args.positional.firstOrNull() ?: "status") {
            "status" -> status(args)
            "find" -> find(args)
            "recent" -> recent(args)
            "read" -> read(args)
            else -> NativeOffloadResult(2, "android-storage: unknown subcommand '$sub'\n$HELP")
        }
    }

    private fun hasAllFiles(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

    private fun status(args: OffloadArgs): NativeOffloadResult {
        val out = JSONObject()
        out.put("allFilesAccess", hasAllFiles())
        out.put("sdRoot", Environment.getExternalStorageDirectory().absolutePath)
        out.put("readable", Environment.getExternalStorageDirectory().canRead())
        runCatching {
            val stat = android.os.StatFs(Environment.getExternalStorageDirectory().absolutePath)
            out.put("freeMb", stat.availableBytes / (1024 * 1024))
            out.put("totalMb", stat.totalBytes / (1024 * 1024))
        }
        if (!hasAllFiles()) {
            out.put(
                "note",
                "without All files access only the app's own files are visible; " +
                    "android-permissions grant all_files asks for it once",
            )
        }
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun root(args: OffloadArgs): File? {
        val base = args.get("root")?.let { File(it) } ?: Environment.getExternalStorageDirectory()
        return base.takeIf { it.isDirectory }
    }

    private fun find(args: OffloadArgs): NativeOffloadResult {
        if (!hasAllFiles()) {
            val res = runBlocking { OffloadPermissionManager.requestAndroidPermission(listOf(Manifest.permission.MANAGE_EXTERNAL_STORAGE)) }
            if (res != OffloadPermissionManager.AndroidPermissionResult.GRANTED && !hasAllFiles()) {
                return NativeOffloadResult(1, "android-storage: needs All files access (permission_denied)\n")
            }
        }
        val base = root(args) ?: return NativeOffloadResult(1, "android-storage: root is not a directory\n")
        val glob = args.get("name")
        val exts = args.get("ext")?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
        val max = (args.get("max")?.toIntOrNull() ?: 50).coerceIn(1, 500)
        val days = args.get("days")?.toIntOrNull()
        val cutoff = days?.let { System.currentTimeMillis() - it * 86_400_000L }

        val hits = JSONArray()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        base.walkTopDown().onEnter { it.name != ".thumbnails" }.forEach { f ->
            if (hits.length() >= max) return@forEach
            if (!f.isFile) return@forEach
            if (cutoff != null && f.lastModified() < cutoff) return@forEach
            if (exts != null && f.extension.lowercase() !in exts) return@forEach
            if (glob != null) {
                // Plain shell-style matching without pulling in a glob library.
                val regex = glob.replace(".", "\\.").replace("*", ".*").replace("?", ".").toRegex(RegexOption.IGNORE_CASE)
                if (!regex.matches(f.name)) return@forEach
            }
            hits.put(
                JSONObject().apply {
                    put("path", f.absolutePath)
                    put("sizeKb", f.length() / 1024)
                    put("modified", fmt.format(Date(f.lastModified())))
                },
            )
        }
        val out = JSONObject()
        out.put("root", base.absolutePath)
        out.put("count", hits.length())
        out.put("files", hits)
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun recent(args: OffloadArgs): NativeOffloadResult {
        val days = args.get("days")?.toIntOrNull() ?: 3
        val cutoff = System.currentTimeMillis() - days * 86_400_000L
        val base = Environment.getExternalStorageDirectory()
        val list = base.walkTopDown()
            .onEnter { it.name != ".thumbnails" }
            .filter { it.isFile && it.lastModified() >= cutoff }
            .sortedByDescending { it.lastModified() }
            .take((args.get("max")?.toIntOrNull() ?: 30).coerceIn(1, 200))
            .toList()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val arr = JSONArray()
        list.forEach { f ->
            arr.put(
                JSONObject().apply {
                    put("path", f.absolutePath)
                    put("sizeKb", f.length() / 1024)
                    put("modified", fmt.format(Date(f.lastModified())))
                },
            )
        }
        val out = JSONObject()
        out.put("days", days)
        out.put("count", arr.length())
        out.put("files", arr)
        return NativeOffloadResult(0, OffloadOutput.formatBody(out.toString(2), args) + "\n")
    }

    private fun read(args: OffloadArgs): NativeOffloadResult {
        val path = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "android-storage: read needs a path\n$HELP")
        val f = File(path)
        if (!f.isFile) return NativeOffloadResult(1, "android-storage: not a file: $path\n")
        // Refuse binaries: the caller wants text, and a megabyte of image bytes
        // in a chat turn helps nobody.
        if (f.length() > 2 * 1024 * 1024) return NativeOffloadResult(1, "android-storage: file is larger than 2 MB\n")
        val text = runCatching { f.readText() }.getOrElse { e ->
            return NativeOffloadResult(1, "android-storage: cannot read: ${e.message}\n")
        }
        return NativeOffloadResult(0, text)
    }

    private companion object {
        const val HELP = """android-storage — shared storage

  android-storage                       access level, free space
  android-storage find --ext jpg,png    search (--name GLOB, --root DIR, --max N, --days N)
  android-storage recent --days 3       newest files
  android-storage read <path>           one text file (up to 2 MB)
"""
    }
}