package com.booknext.app.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D6～D7 重新设计（阶段二）：句级缓存表的两条硬约束必须有测试守住，不能只靠代码审查：
 * 1. origin 只能是 explicit_sentence（这张表永远不存在「整段回退凑数」的数据）。
 * 2. 建表 SQL 和实体字段要对得上，防止以后谁改了字段却忘了同步迁移脚本。
 */
class BilingualSentenceTranslationTest {

    @Test
    fun explicitFactoryAlwaysSetsExplicitOrigin() {
        val row = BilingualSentenceTranslationEntity.explicit(
            bookId = "b1",
            chapter = "chapter3.xhtml",
            paragraphKey = "chapter3.xhtml#12",
            sentenceIndex = 3,
            sourceHash = "abc123",
            sourceText = "Hello world.",
            targetLang = "zh-CN",
            engine = "openai",
            model = "gpt",
            promptVersion = 1,
            glossaryVersion = 1,
            translation = "你好世界。",
        )
        assertEquals(BilingualSentenceOrigin.EXPLICIT_SENTENCE, row.origin)
        assertEquals("explicit_sentence", row.origin)
    }

    @Test
    fun defaultConstructorOriginIsAlsoExplicit() {
        // 即便有人绕开 explicit() 工厂函数直接构造，默认值也必须是「显式逐句」而不是空字符串，
        // 否则旧数据或疏漏的调用点会悄悄混入未声明来源的行。
        val row = BilingualSentenceTranslationEntity(
            bookId = "b1",
            chapter = "c1.xhtml",
            paragraphKey = "c1.xhtml#0",
            sentenceIndex = 0,
            sourceHash = "h",
            sourceText = "t",
            targetLang = "zh-CN",
            engine = "e",
            model = "m",
            promptVersion = 1,
            glossaryVersion = 1,
            translation = "tr",
        )
        assertEquals(BilingualSentenceOrigin.EXPLICIT_SENTENCE, row.origin)
    }

    @Test
    fun createTableSqlDeclaresEveryEntityColumn() {
        val sql = BilingualSentenceSchema.CREATE_TABLE
        for (column in listOf(
            "bookId", "chapter", "paragraphKey", "sentenceIndex", "sourceHash", "sourceText",
            "targetLang", "engine", "model", "promptVersion", "glossaryVersion", "translation",
            "origin", "updatedAt",
        )) {
            assertTrue("建表 SQL 缺少列 $column", sql.contains("`$column`"))
        }
        assertTrue(sql.contains("bilingual_sentence_translations"))
    }

    @Test
    fun indicesCoverBookAndChapterAndParagraphLookups() {
        val sql = BilingualSentenceSchema.CREATE_INDICES.joinToString("\n")
        assertTrue(sql.contains("(`bookId`)"))
        assertTrue(sql.contains("(`bookId`, `chapter`)"))
        assertTrue(sql.contains("(`bookId`, `paragraphKey`)"))
    }
}
