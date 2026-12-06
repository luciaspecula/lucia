package com.openminis.app.files

import java.io.File
import java.util.zip.ZipInputStream

/**
 * Text extraction for the file index. Plain formats are read directly; DOCX is
 * unzipped and stripped of tags (it is a zip of XML, no library needed). PDF is
 * attempted only when a sidecar `.txt` exists — inventing a PDF parser here
 * would produce confident garbage, which is worse than an honest skip.
 */
object FileText {

    private val textExt = setOf(
        "txt", "md", "markdown", "json", "jsonl", "csv", "tsv", "xml", "yaml", "yml",
        "kt", "java", "py", "js", "ts", "tsx", "jsx", "go", "rs", "c", "h", "cpp",
        "sh", "sql", "html", "css", "toml", "ini", "log",
    )

    fun read(file: File): String? {
        val ext = file.extension.lowercase()
        return when {
            ext in textExt -> runCatching { file.readText() }.getOrNull()?.take(MAX_CHARS)
            ext == "docx" -> runCatching { docx(file) }.getOrNull()?.take(MAX_CHARS)
            File(file.parentFile, file.nameWithoutExtension + ".txt").isFile ->
                runCatching { File(file.parentFile, file.nameWithoutExtension + ".txt").readText() }.getOrNull()?.take(MAX_CHARS)
            else -> null
        }?.takeIf { it.isNotBlank() }
    }

    private fun docx(file: File): String {
        val sb = StringBuilder()
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "word/document.xml") {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    sb.append(
                        xml.replace(Regex("</w:p>"), "\n")
                            .replace(Regex("<[^>]+>"), " ")
                            .replace(Regex("[ \\t]+"), " ")
                    )
                    break
                }
            }
        }
        return sb.toString()
    }

    private const val MAX_CHARS = 400_000
}
