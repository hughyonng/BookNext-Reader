package com.booknext.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 按文件头判断真实格式 */
class BookFormatTest {

    private fun tmp(bytes: ByteArray): File = File.createTempFile("bn_f_", ".bin").apply { deleteOnExit(); writeBytes(bytes) }

    private fun zip(vararg names: String): File {
        val f = File.createTempFile("bn_z_", ".zip").apply { deleteOnExit() }
        ZipOutputStream(f.outputStream()).use { z -> names.forEach { z.putNextEntry(ZipEntry(it)); z.write(1); z.closeEntry() } }
        return f
    }

    @Test
    fun detectsByContent() {
        assertEquals("pdf", BookFormat.detect("a.epub", tmp("%PDF-1.4 ...".toByteArray())))
        val mobi = ByteArray(80).also { "BOOKMOBI".toByteArray().copyInto(it, 60) }
        assertEquals("azw3", BookFormat.detect("a.azw3", tmp(mobi)))
        assertEquals("mobi", BookFormat.detect("a.bin", tmp(mobi)))
        assertEquals("epub", BookFormat.detect("a.epub", zip("mimetype", "META-INF/container.xml")))
        assertEquals("docx", BookFormat.detect("a.docx", zip("word/document.xml")))
        assertNull(BookFormat.detect("a.zip", zip("random.txt")))
        assertEquals("txt", BookFormat.detect("a.txt", tmp("第一章 开端".toByteArray())))
        assertEquals("txt", BookFormat.detect("readme", tmp("hello".toByteArray())))
        assertNull(BookFormat.detect("a.exe", tmp(byteArrayOf(0x4D, 0x5A, 0, 0, 1))))
    }
}
