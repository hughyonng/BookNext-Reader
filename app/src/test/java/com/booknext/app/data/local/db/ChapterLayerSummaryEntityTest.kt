package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B5 新增：分层摘要表的硬约束测试。
 * 1. 建表 SQL 和实体字段要对得上。
 * 2. 主键必须是 bookId+layerIndex，同一层再存一次是覆盖，不会重复堆积。
 */
class ChapterLayerSummaryEntityTest {

    @Test
    fun createTableSqlDeclaresEveryEntityColumn() {
        val sql = ChapterLayerSummarySchema.CREATE_TABLE
        for (column in listOf("bookId", "layerIndex", "startChapter", "endChapter", "summary", "model", "updatedAt")) {
            assertTrue("建表 SQL 缺少列 $column", sql.contains("`$column`"))
        }
        assertTrue(sql.contains("chapter_layer_summaries"))
        assertTrue(sql.contains("PRIMARY KEY(`bookId`,`layerIndex`)"))
    }

    @Test
    fun indexCoversBookLookup() {
        assertTrue(ChapterLayerSummarySchema.CREATE_INDEX.contains("(`bookId`)"))
    }

    @Test
    fun entityDefaultsAreSane() {
        val row = ChapterLayerSummaryEntity(bookId = "b1", layerIndex = 0, startChapter = 0, endChapter = 29, summary = "这一层讲了什么")
        assertEquals("", row.model)
    }
}
