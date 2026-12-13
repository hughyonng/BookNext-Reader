package com.booknext.app.voice

import java.io.File
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

internal object TarBz2Extractor {
    fun extract(archive: File, destination: File) {
        val root = destination.canonicalFile
        root.mkdirs()
        BZip2CompressorInputStream(archive.inputStream().buffered(), true).use { bzip ->
            TarArchiveInputStream(bzip).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val target = File(root, entry.name).canonicalFile
                    require(
                        target.path == root.path ||
                            target.path.startsWith(root.path + File.separator),
                    ) { "压缩包包含非法路径：${entry.name}" }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().buffered().use { output -> tar.copyTo(output) }
                    }
                }
            }
        }
    }
}
