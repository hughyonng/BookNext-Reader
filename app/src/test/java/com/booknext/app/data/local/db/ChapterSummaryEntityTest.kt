package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B4 新增：逐章摘要表的硬约束测试。
 * 1. 建表 SQL 和实体字段要对得上。
 * 2. 主键必须是 bookId+chapterIndex，同一章再存一次是覆盖，不会重复堆积。
 */
class ChapterSummaryEntityTest {

    @Test
    fun createTableSqlDeclaresEveryEntityColumn() {
        val sql = ChapterSummarySchema.CREATE_TABLE
        for (column in listOf("bookId", "chapterIndex", "summary", "model", "updatedAt")) {
            assertTrue("建表 SQL 缺少列 $column", sql.contains("`$column`"))
        }
        assertTrue(sql.contains("chapter_summaries"))
        assertTrue(sql.contains("PRIMARY KEY(`bookId`,`chapterIndex`)"))
    }

    @Test
    fun indexCoversBookLookup() {
        assertTrue(ChapterSummarySchema.CREATE_INDEX.contains("(`bookId`)"))
    }

    @Test
    fun entityDefaultsAreSane() {
        val row = ChapterSummaryEntity(bookId = "b1", chapterIndex = 0, summary = "这一章讲了什么")
        assertEquals("", row.model)
    }
}
