package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B4 新增：逐章人物记录表的硬约束测试。
 * 1. 建表 SQL 和实体字段要对得上。
 * 2. 主键必须是 bookId+chapterIndex+name（不是只有 name），否则不同书、不同章的同名人物会互相覆盖。
 */
class ChapterCharacterEntityTest {

    @Test
    fun createTableSqlDeclaresEveryEntityColumn() {
        val sql = ChapterCharacterSchema.CREATE_TABLE
        for (column in listOf("bookId", "chapterIndex", "name", "note")) {
            assertTrue("建表 SQL 缺少列 $column", sql.contains("`$column`"))
        }
        assertTrue(sql.contains("chapter_characters"))
        assertTrue(sql.contains("PRIMARY KEY(`bookId`,`chapterIndex`,`name`)"))
    }

    @Test
    fun indicesCoverBookAndBookNameLookup() {
        assertTrue(ChapterCharacterSchema.CREATE_INDEX_BOOK.contains("(`bookId`)"))
        assertTrue(ChapterCharacterSchema.CREATE_INDEX_BOOK_NAME.contains("(`bookId`, `name`)"))
    }

    @Test
    fun entityDefaultsAreSane() {
        val row = ChapterCharacterEntity(bookId = "b1", chapterIndex = 0, name = "韩立")
        assertEquals("", row.note)
    }
}
