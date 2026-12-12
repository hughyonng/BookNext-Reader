package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeGoldenEvaluationTest {
    @Test
    fun matchesEventsOneToOneAndComputesCoreMetrics() {
        val golden = listOf(
            goldenEvent("core-1", KnowledgeGoldenEvaluation.EventImportance.CORE, "许秀云拒绝复婚"),
            goldenEvent("scene-1", KnowledgeGoldenEvaluation.EventImportance.SCENE, "许秋云来访"),
        )
        val extracted = listOf(
            extractedEvent(0, "许秀云拒绝与郑百如复婚", "那是万万不能答应的", "许秀云", "郑百如"),
            extractedEvent(1, "许秀云拒绝与郑百如复婚", "那是万万不能答应的", "许秀云"),
            extractedEvent(2, "许秋云来访", "许秋云来访", "许秋云"),
            extractedEvent(3, "许琴进入会议室", "许琴进入会议室", "许琴"),
        )
        val report = KnowledgeGoldenEvaluation.evaluate(
            listOf(
                KnowledgeGoldenEvaluation.GoldenChapter(
                    chapterIndex = 12,
                    title = "未圆的月亮",
                    events = golden,
                    items = listOf(
                        KnowledgeGoldenEvaluation.GoldenItem(
                            id = "letter",
                            importance = KnowledgeGoldenEvaluation.ItemImportance.KEY,
                            name = "八姐的信",
                        ),
                    ),
                ),
            ),
            mapOf(
                12 to KnowledgeGoldenEvaluation.ExtractedChapter(
                    chapterIndex = 12,
                    events = extracted,
                    items = listOf(
                        KnowledgeGoldenEvaluation.ExtractedItem("八姐的信", accepted = true),
                        KnowledgeGoldenEvaluation.ExtractedItem("旧衣服", accepted = true),
                    ),
                ),
            ),
        )

        assertEquals(2, report.acceptedEvents)
        assertEquals(1.0, report.coreRecall, 0.0001)
        assertEquals(1.0 / 4.0, report.corePrecision, 0.0001)
        assertEquals(1, report.microActionCount)
        assertEquals(1, report.matchedKeyItems)
        assertEquals(0.5, report.keyItemPrecision, 0.0001)
        assertTrue(report.chapters.single().missedCoreEventIds.isEmpty())
        assertEquals(listOf(1, 3), report.chapters.single().unmatchedExtractedEvents.map { it.index })
    }

    @Test
    fun missingCoreEventIsReportedAsRecallMiss() {
        val golden = listOf(
            KnowledgeGoldenEvaluation.GoldenEvent(
                id = "core-1",
                importance = KnowledgeGoldenEvaluation.EventImportance.CORE,
                summary = "金东水救人",
                evidenceAnchors = listOf("金东水跳河救起许秀云"),
                matchTerms = listOf("金东水", "救人", "跳河", "许秀云"),
            ),
            KnowledgeGoldenEvaluation.GoldenEvent(
                id = "core-2",
                importance = KnowledgeGoldenEvaluation.EventImportance.CORE,
                summary = "颜少春宣布恢复职务",
                evidenceAnchors = listOf("恢复你支部书记的职务"),
                matchTerms = listOf("颜少春", "恢复", "支部书记"),
            ),
        )
        val report = KnowledgeGoldenEvaluation.evaluate(
            listOf(
                KnowledgeGoldenEvaluation.GoldenChapter(
                    chapterIndex = 42,
                    title = "三",
                    events = golden,
                ),
            ),
            mapOf(
                42 to KnowledgeGoldenEvaluation.ExtractedChapter(
                    chapterIndex = 42,
                    events = listOf(
                        extractedEvent(0, "金东水跳河救起许秀云", "金东水跳河救起许秀云", "金东水", "许秀云"),
                    ),
                ),
            ),
        )

        assertEquals(0.5, report.coreRecall, 0.0001)
        assertEquals(listOf("core-2"), report.chapters.single().missedCoreEventIds)
    }

    @Test
    fun detectsMicroActionOnlyWhenNoStateChangeIsPresent() {
        assertTrue(
            KnowledgeGoldenEvaluation.isLikelyMicroAction(
                "许琴进入会议室，加入年轻姑娘们中间",
                listOf("许琴"),
            ),
        )
        assertFalse(
            KnowledgeGoldenEvaluation.isLikelyMicroAction(
                "许琴进入会议室后决定拒绝许贞的安排",
                listOf("许琴"),
            ),
        )
    }

    private fun goldenEvent(
        id: String,
        importance: KnowledgeGoldenEvaluation.EventImportance,
        summary: String,
    ) = KnowledgeGoldenEvaluation.GoldenEvent(
        id = id,
        importance = importance,
        summary = summary,
        evidenceAnchors = listOf(summary),
        matchTerms = summary.chunked(3).take(3),
    )

    private fun extractedEvent(
        index: Int,
        text: String,
        evidence: String,
        vararg participants: String,
    ) = KnowledgeGoldenEvaluation.ExtractedEvent(
        index = index,
        text = text,
        evidence = evidence,
        participants = participants.toList(),
    )
}
