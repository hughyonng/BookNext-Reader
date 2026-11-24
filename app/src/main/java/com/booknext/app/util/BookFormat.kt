package com.booknext.app.util

import java.io.File
import java.util.zip.ZipFile

/** 按文件头判断真实格式（扩展名只作参考），防止把别的文件当成书导入 */
object BookFormat {

    val SUPPORTED = setOf("epub", "pdf", "txt", "mobi", "azw3", "azw", "docx", "doc")

    fun detect(fileName: String, file: File): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase().trim()
        val head = ByteArray(4096)
        val n = file.inputStream().use { input ->
            var total = 0
            while (total < head.size) {
                val r = input.read(head, total, head.size - total)
                if (r < 0) break
                total += r
            }
            total
        }
        if (n <= 0) return null
        fun at(o: Int, s: String) = o + s.length <= n && String(head, o, s.length, Charsets.ISO_8859_1) == s

        if (at(0, "%PDF")) return "pdf"
        if (at(60, "BOOKMOBI") || at(60, "TEXtREAd")) return if (ext == "azw3" || ext == "azw") ext else "mobi"
        if (at(0, "PK\u0003\u0004")) {
            val names = try {
                ZipFile(file).use { z -> z.entries().asSequence().map { it.name }.take(4000).toSet() }
            } catch (_: Exception) {
                return null
            }
            return when {
                "word/document.xml" in names -> "docx"
                "mimetype" in names || "META-INF/container.xml" in names -> "epub"
                else -> null
            }
        }
        if (n >= 4 && (head[0].toInt() and 0xFF) == 0xD0 && (head[1].toInt() and 0xFF) == 0xCF &&
            (head[2].toInt() and 0xFF) == 0x11 && (head[3].toInt() and 0xFF) == 0xE0
        ) {
            return if (ext == "doc") "doc" else null
        }
        if (ext in setOf("txt", "text", "md")) return "txt"
        // 没有扩展名或扩展名不认识：没有 0 字节就当成纯文本
        if (ext !in SUPPORTED && (0 until n).none { head[it].toInt() == 0 }) return "txt"
        return null
    }
}
