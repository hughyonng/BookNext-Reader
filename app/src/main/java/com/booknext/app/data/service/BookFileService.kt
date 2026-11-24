package com.booknext.app.data.service

import android.content.Context
import com.booknext.app.util.TxtToEpubConverter
import dagger.hilt.android.qualifiers.ApplicationContext
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** 本地文件转换：Word → TXT、TXT → EPUB（全部在手机上完成，不联网） */
@Singleton
class BookFileService @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun convertDocToTxt(file: File): File? {
        return try {
            val outFile = File(context.filesDir, "books/${file.nameWithoutExtension}_${file.length()}_extracted.txt")
            outFile.parentFile?.mkdirs()
            if (outFile.exists() && outFile.length() > 0) return outFile
            val text = XWPFDocument(file.inputStream()).use { doc ->
                doc.paragraphs.joinToString("\n") { it.text }
            }
            outFile.writeText(text)
            outFile
        } catch (e: Exception) {
            android.util.Log.w("BookFileService", "提取Word文本失败: ${e.message}")
            null
        }
    }

    fun convertTxtToEpub(txtFile: File, bookId: String, title: String): File? {
        val epubCache = File(context.cacheDir, "epub_from_txt_v2_${bookId}.epub") // v2：打开时不再先停在目录页
        return try {
            if (epubCache.exists() && epubCache.length() > 0) {
                epubCache
            } else {
                TxtToEpubConverter.convert(
                    txtFile = txtFile, outputFile = epubCache,
                    bookTitle = title.ifEmpty { txtFile.nameWithoutExtension },
                    bookId = bookId,
                )
                if (epubCache.exists() && epubCache.length() > 0) epubCache else null
            }
        } catch (e: Exception) {
            android.util.Log.w("BookFileService", "TXT→EPUB转换失败: ${e.message}")
            null
        }
    }
}
