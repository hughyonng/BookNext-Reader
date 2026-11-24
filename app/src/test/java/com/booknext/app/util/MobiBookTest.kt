package com.booknext.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/** MOBI 解析与转 EPUB：用测试里现造的 MOBI 文件（结构与真实 Kindle 文件相同） */
class MobiBookTest {

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun u32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    /** 每个字节都按「字面量」写成 PalmDOC：0x09～0x7F 原样，其余用 0x01 + 字节 */
    private fun literalPalmDoc(b: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        for (x in b) {
            val v = x.toInt() and 0xFF
            if (v == 0 || v in 0x09..0x7F) o.write(v) else { o.write(1); o.write(v) }
        }
        return o.toByteArray()
    }

    private fun buildMobi(
        html: String,
        title: String,
        author: String,
        compress: Boolean = false,
        image: ByteArray? = null,
        encryption: Int = 0,
    ): ByteArray {
        val text = html.toByteArray(Charsets.UTF_8)
        val chunks = (text.indices step 4096).map { text.copyOfRange(it, minOf(it + 4096, text.size)) }
        val textRecs = chunks.map { if (compress) literalPalmDoc(it) else it }

        fun exthRec(type: Int, payload: ByteArray) = u32(type) + u32(payload.size + 8) + payload
        var body = exthRec(503, title.toByteArray()) + exthRec(100, author.toByteArray())
        var count = 2
        if (image != null) { body += exthRec(201, u32(0)); count++ }
        var exth = "EXTH".toByteArray() + u32(12 + body.size) + u32(count) + body
        while (exth.size % 4 != 0) exth += byteArrayOf(0)

        val hl = 0xE8
        val mobi = ByteArray(hl)
        fun put(at: Int, b: ByteArray) = b.copyInto(mobi, at - 16) // 记录 0 里的偏移 → mobi 头里的位置
        put(0x10, "MOBI".toByteArray())
        put(0x14, u32(hl))
        put(0x18, u32(2))
        put(0x1C, u32(65001))
        put(0x24, u32(6))
        val firstImage = if (image != null) 1 + textRecs.size else -1
        put(0x6C, u32(firstImage))
        put(0x80, u32(0x40))
        put(0xF2, u16(0))
        val palm = u16(if (compress) 2 else 1) + u16(0) + u32(text.size) + u16(textRecs.size) +
            u16(4096) + u16(encryption) + u16(0)
        val nameOffset = palm.size + mobi.size + exth.size
        put(0x54, u32(nameOffset))
        put(0x58, u32(title.toByteArray().size))
        val record0 = palm + mobi + exth + title.toByteArray() + ByteArray(2)
        val records = listOf(record0) + textRecs + listOfNotNull(image)

        val header = ByteArray(78)
        "testbook".toByteArray().copyInto(header, 0)
        "BOOKMOBI".toByteArray().copyInto(header, 60)
        u16(records.size).copyInto(header, 76)
        val out = ByteArrayOutputStream()
        out.write(header)
        var off = 78 + records.size * 8 + 2
        records.forEachIndexed { i, r -> out.write(u32(off)); out.write(u32(i * 2)); off += r.size }
        out.write(ByteArray(2))
        records.forEach { out.write(it) }
        return out.toByteArray()
    }

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 1, 2, 3, 4)

    private fun sampleHtml(): String {
        val para = "<p>天下大势&nbsp;分久必合，合久必分。</p>"
        return "<html><head><title>x</title><style>p{color:red}</style></head><body>" +
            "<h2>第一章 开端</h2>" + para.repeat(300) +
            "<mbp:pagebreak/><h2>第二章 风起</h2><p>甲&amp;乙 <b>粗体<i>斜体</b> 未闭合</p><img recindex=\"00001\">" +
            "</body></html>"
    }

    @Test
    fun palmDocBackReference() {
        val src = "abc".toByteArray() + byteArrayOf(0x80.toByte(), 0x1B) // 距离 3、长度 6
        assertEquals("abcabcabc", String(MobiBook.palmDocDecompress(src)))
    }

    @Test
    fun palmDocSpacePlusChar() {
        assertEquals(" A", String(MobiBook.palmDocDecompress(byteArrayOf(0xC1.toByte()))))
    }

    @Test
    fun trailingEntriesAreStripped() {
        val rec = "hello".toByteArray() + byteArrayOf(0x41, 0x42, 0x83.toByte())
        assertEquals(3, MobiBook.trailingSize(rec, 0b10))
        val mb = "hiX".toByteArray() + byteArrayOf(0x01)
        assertEquals(2, MobiBook.trailingSize(mb, 0b1))
    }

    @Test
    fun readsTitleAndAuthor() {
        val book = MobiBook.parse(buildMobi("<p>正文</p>", "测试书", "作者甲"))
        assertEquals("测试书", book.title)
        assertEquals(listOf("作者甲"), book.authors)
    }

    @Test
    fun convertsToWellFormedEpub() {
        val src = File.createTempFile("bn_t_", ".mobi").apply { deleteOnExit() }
        src.writeBytes(buildMobi(sampleHtml(), "测试书", "作者甲", compress = true, image = png))
        val out = File.createTempFile("bn_t_", ".epub").apply { deleteOnExit() }
        MobiToEpub.convert(src, out)

        ZipFile(out).use { z ->
            val first = z.entries().nextElement()
            assertEquals("mimetype", first.name)
            assertEquals(ZipEntry.STORED, first.method)
            val opf = z.getInputStream(z.getEntry("OEBPS/content.opf")).use { String(it.readBytes()) }
            assertTrue(opf.contains("<dc:title>测试书</dc:title>"))
            assertTrue(opf.contains("<dc:creator>作者甲</dc:creator>"))
            assertNotNull(z.getEntry("OEBPS/images/cover.png"))
            val db = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            val chapters = z.entries().asSequence().filter { it.name.matches(Regex("OEBPS/ch\\d+\\.xhtml")) }.toList()
            assertEquals(2, chapters.size)
            for (c in chapters + listOf(z.getEntry("OEBPS/nav.xhtml"), z.getEntry("OEBPS/content.opf"), z.getEntry("OEBPS/toc.ncx"))) {
                z.getInputStream(c).use { db.parse(it) } // 解析不了会抛异常
            }
            val ch1 = z.getInputStream(z.getEntry("OEBPS/ch1.xhtml")).use { String(it.readBytes()) }
            assertTrue(ch1.contains("天下大势\u00A0分久必合"))
            assertTrue(!ch1.contains("color:red"))
            val ch2 = z.getInputStream(z.getEntry("OEBPS/ch2.xhtml")).use { String(it.readBytes()) }
            assertTrue(ch2.contains("甲&amp;乙"))
            assertTrue(ch2.contains("<img src=\"images/img"))
            val nav = z.getInputStream(z.getEntry("OEBPS/nav.xhtml")).use { String(it.readBytes()) }
            assertTrue(nav.contains("第一章 开端"))
            assertTrue(nav.contains("第二章 风起"))
        }
    }

    @Test
    fun drmIsRejectedWithChineseMessage() {
        val src = File.createTempFile("bn_t_", ".mobi").apply { deleteOnExit() }
        src.writeBytes(buildMobi("<p>x</p>", "t", "a", encryption = 2))
        try {
            MobiToEpub.convert(src, File.createTempFile("bn_t_", ".epub").apply { deleteOnExit() })
            fail("应该拒绝 DRM 文件")
        } catch (e: MobiException) {
            assertTrue(e.message!!.contains("DRM"))
        }
    }

    @Test
    fun sanitizerBalancesTags() {
        assertEquals("<p>a<b>b</b></p>c", HtmlToXhtml.convert("<p>a<b>b</p>c</i>"))
        assertEquals("<p>x<br/>y</p>", HtmlToXhtml.convert("<P>x<BR>y"))
        assertEquals("1 &lt; 2", HtmlToXhtml.convert("1 &lt; 2<script>alert(1)</script>"))
    }

    @Test
    fun base32() {
        assertEquals(1, MobiBook.base32("0001"))
        assertEquals(32 + 10, MobiBook.base32("001A"))
    }
}
