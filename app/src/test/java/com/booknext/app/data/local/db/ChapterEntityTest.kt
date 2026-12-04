package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B1 新增：持久化章节表的硬约束测试，不只靠代码审查。
 * 1. 建表 SQL 和实体字段要对得上，防止以后谁改了字段却忘了同步迁移脚本。
 * 2. Upsert 主键必须是 bookId+chapterIndex，不能是别的组合，否则换书或重新解析会写错行。
 */
class ChapterEntityTest {

    @Test
    fun createTableSqlDeclaresEveryEntityColumn() {
        val sql = ChapterSchema.CREATE_TABLE
        for (column in listOf("bookId", "chapterIndex", "title", "href", "charCount", "updatedAt")) {
            assertTrue("建表 SQL 缺少列 $column", sql.contains("`$column`"))
        }
        assertTrue(sql.contains("chapters"))
        assertTrue(sql.contains("PRIMARY KEY(`bookId`,`chapterIndex`)"))
    }

    @Test
    fun indexCoversBookLookup() {
        assertTrue(ChapterSchema.CREATE_INDEX.contains("(`bookId`)"))
    }

    @Test
    fun entityDefaultsAreSane() {
        val row = ChapterEntity(bookId = "b1", chapterIndex = 0, title = "第一章")
        assertEquals("", row.href)
        assertEquals(0, row.charCount)
    }
}
