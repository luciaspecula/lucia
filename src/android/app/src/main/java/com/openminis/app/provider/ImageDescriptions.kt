package com.openminis.app.provider

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * [T-image-stubs] Краткие описания картинок, привязанные к их linux-пути
 * (например /var/minis/attachments/uploads/photo.jpg).
 *
 * Одно описание на файл — файл `<sha1(путь)>.txt` в filesDir/image-descriptions.
 * Маленькие, атомарная запись, никаких org.json (JVM-тесты его заглушают).
 * Читают их [ImageStubs] при сборке запроса (через лямбду из ChatViewModel).
 */
object ImageDescriptions {

    private const val DIR = "image-descriptions"

    private fun fileFor(context: Context, linuxPath: String): File {
        val dir = File(context.filesDir, DIR)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, sha1(linuxPath) + ".txt")
    }

    fun get(context: Context, linuxPath: String?): String? {
        if (linuxPath.isNullOrBlank()) return null
        return runCatching {
            val f = fileFor(context, linuxPath)
            if (!f.exists()) null else f.readText(Charsets.UTF_8).trim().ifEmpty { null }
        }.getOrNull()
    }

    fun put(context: Context, linuxPath: String, description: String) {
        if (linuxPath.isBlank() || description.isBlank()) return
        runCatching {
            val f = fileFor(context, linuxPath)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(description.trim(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }

    internal fun sha1(s: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }
}
