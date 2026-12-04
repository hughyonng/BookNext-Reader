package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B8 新增：逐章地点记录表的硬约束测试，范式同 [ChapterCharacterEntityTest]。
 */
class ChapterPlaceEntityTest {

    @Test
    fun createTableSqlDeclaresEveryEntityColumn() {
        val sql = ChapterPlaceSchema.CREATE_TABLE
        for (column in listOf("bookId", "chapterIndex", "name")) {
            assertTrue("建表 SQL 缺少列 $column", sql.contains("`$column`"))
        }
        assertTrue(sql.contains("chapter_places"))
        assertTrue(sql.contains("PRIMARY KEY(`bookId`,`chapterIndex`,`name`)"))
    }

    @Test
    fun indicesCoverBookAndBookNameLookup() {
        assertTrue(ChapterPlaceSchema.CREATE_INDEX_BOOK.contains("(`bookId`)"))
        assertTrue(ChapterPlaceSchema.CREATE_INDEX_BOOK_NAME.contains("(`bookId`, `name`)"))
    }

    @Test
    fun entityHoldsTheThreeKeyFields() {
        val row = ChapterPlaceEntity(bookId = "b1", chapterIndex = 2, name = "青云门")
        assertEquals("b1", row.bookId)
        assertEquals(2, row.chapterIndex)
        assertEquals("青云门", row.name)
    }
}
