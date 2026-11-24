package com.booknext.app.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

/** TXT 编码识别：UTF-8 和 GBK 的中文都要读对 */
class EncodingDetectorTest {

    private val sample = "第一章 开端\n天下大势，分久必合，合久必分。"

    private fun tempFile(bytes: ByteArray): File =
        File.createTempFile("enc", ".txt").apply {
            deleteOnExit()
            writeBytes(bytes)
        }

    @Test
    fun readsUtf8() {
        val f = tempFile(sample.toByteArray(Charsets.UTF_8))
        assertEquals(sample, EncodingDetector.readText(f))
        assertEquals(2, EncodingDetector.readLines(f).size)
    }

    @Test
    fun fallsBackToGbk() {
        val f = tempFile(sample.toByteArray(Charset.forName("GBK")))
        assertEquals(sample, EncodingDetector.readText(f))
        assertEquals("第一章 开端", EncodingDetector.readLines(f).first())
    }
}
