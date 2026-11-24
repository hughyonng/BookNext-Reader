package com.booknext.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 书名 / 作者识别（规则与网页版一致：宁可少拆也不要拆错） */
class BookNameTest {
    @Test
    fun removesDownloadSiteSuffix() {
        assertEquals("三体", BookName.clean("三体 (Z-Library)"))
    }

    @Test
    fun parsesCommonFileNames() {
        assertEquals("三体" to "刘慈欣", BookName.parse("《三体》刘慈欣.epub"))
        assertEquals("百年孤独" to "加西亚·马尔克斯", BookName.parse("百年孤独 (加西亚·马尔克斯).pdf"))
        assertEquals("活着" to "", BookName.parse("活着.txt"))
    }

    @Test
    fun rejectsUselessMetadata() {
        assertNull(BookName.cleanMetaTitle("Microsoft Word - 文档1.doc"))
        assertNull(BookName.cleanMetaTitle("untitled"))
        assertNull(BookName.cleanMetaTitle("SSReader Print"))
        assertEquals("三体", BookName.cleanMetaTitle("三体"))
        assertNull(BookName.cleanMetaAuthor("Administrator"))
        assertEquals("刘慈欣", BookName.cleanMetaAuthor("刘慈欣"))
    }

    @Test
    fun bookMetadataWinsOverFileName() {
        val g = BookName.resolve("abc123.epub", "abc123", "", RawMeta("三体", "刘慈欣"))
        assertEquals("三体", g.title)
        assertEquals("刘慈欣", g.author)
        assertEquals("book", g.titleFrom)
        val keep = BookName.resolve("活着.txt", "活着", "余华", null)
        assertEquals("活着", keep.title)
        assertEquals("余华", keep.author)
    }
}
