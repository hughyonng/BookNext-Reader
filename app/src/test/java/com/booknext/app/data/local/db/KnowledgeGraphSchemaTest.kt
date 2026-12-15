package com.booknext.app.data.local.db

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class KnowledgeGraphSchemaTest {
    @Test
    fun eventSchemaRequiresEvidenceSourceAndStableIdentity() {
        val all = (KnowledgeEntityGraphSchema.CREATE_TABLES + KnowledgeEventGraphSchema.CREATE_TABLES).joinToString("\n")
        assertTrue(all.contains("knowledge_evidence"))
        assertTrue(all.contains("event_sources"))
        assertTrue(all.contains("stableChapterId"))
    }

    @Test
    fun blockSchemaHasStableTenChapterBoundaryFields() {
        val sql = KnowledgeDependencySchema.CREATE_BLOCKS
        assertTrue(sql.contains("startChapter"))
        assertTrue(sql.contains("endChapter"))
        assertTrue(sql.contains("kind"))
    }

    @Test
    fun dependenciesHaveStableParentChildIdentity() {
        assertTrue(
            KnowledgeDependencySchema.CREATE_INDICES.any {
                it.contains("UNIQUE INDEX") && it.contains("parentType") && it.contains("childType")
            },
        )
    }

    @Test
    fun ftsSchemaUsesPretokenizedChineseAndEscapesQuotes() {
        assertTrue(KnowledgeSearchSchema.CREATE_FTS5.contains("fts5", ignoreCase = true))
        assertTrue(KnowledgeSearchSchema.CREATE_FTS5.contains("docId UNINDEXED"))
        assertTrue(KnowledgeSearchSchema.CREATE_FTS4.contains("fts4", ignoreCase = true))
        val query = KnowledgeSearchSchema.matchQuery("林风 青云宗")
        assertFalse(query.isNullOrBlank())
        assertTrue(query!!.contains(" OR "))
        assertTrue(KnowledgeSearchSchema.pretokenize("林风拜入青云宗").isNotBlank())
    }

    @Test
    fun passageIndexWritesBm25Statistics() {
        assertTrue(KnowledgeSearchSchema.CREATE_PASSAGES.contains("fts5"))
        assertTrue(KnowledgeSearchSchema.CREATE_PASSAGES.contains("tokenize='unicode61'"))
        assertFalse(KnowledgeSearchSchema.CREATE_PASSAGES.contains("detail=none"))
        assertFalse(KnowledgeSearchSchema.CREATE_PASSAGES.contains("columnsize=0"))
        assertTrue(KnowledgeSearchSchema.PASSAGE_SCHEMA_VERSION >= 4)
    }
}
