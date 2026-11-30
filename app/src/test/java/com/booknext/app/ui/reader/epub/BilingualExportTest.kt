package com.booknext.app.ui.reader.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BilingualExportTest {
    private val row = BilingualExportRow(
        chapter = "c1.xhtml",
        chapterTitle = "第一章",
        paragraphKey = "c1.xhtml|0|a",
        source = "Hello world.",
        translation = "你好，世界。",
    )

    @Test
    fun dualExportKeepsSourceAndTranslation() {
        val doc = BilingualExport.build(
            bookTitle = "Book", author = "Author", mode = BilingualMode.DUAL,
            rows = listOf(row), chapterIndex = 2, chapterTitle = "第一章",
        )
        assertEquals("Book_003_第一章_英中对照.md", doc.fileName)
        assertTrue(doc.content.contains("Hello world."))
        assertTrue(doc.content.contains("你好，世界。"))
    }

    @Test
    fun translationOnlyOmitsSource() {
        val doc = BilingualExport.build(
            bookTitle = "Book", author = "", mode = BilingualMode.ONLY_TRANSLATION,
            rows = listOf(row),
        )
        assertFalse(doc.content.contains("Hello world."))
        assertTrue(doc.content.contains("你好，世界。"))
    }

    @Test
    fun invalidFileNameCharactersAreSanitized() {
        assertEquals("A_B_C", BilingualExport.safeName(" A/B:C "))
    }

    @Test
    fun ordersParagraphsByNumericIndexNotStringKey() {
        val rows = listOf(
            row.copy(paragraphKey = "c1.xhtml|10|a", source = "ten", translation = "十"),
            row.copy(paragraphKey = "c1.xhtml|2|a", source = "two", translation = "二"),
            row.copy(paragraphKey = "c1.xhtml|1|a", source = "one", translation = "一"),
        )
        val doc = BilingualExport.build(
            bookTitle = "Book",
            author = "",
            mode = BilingualMode.DUAL,
            rows = rows,
            chapterOrder = mapOf("c1.xhtml" to 0),
        )
        assertTrue(doc.content.indexOf("one") < doc.content.indexOf("two"))
        assertTrue(doc.content.indexOf("two") < doc.content.indexOf("ten"))
    }
}
