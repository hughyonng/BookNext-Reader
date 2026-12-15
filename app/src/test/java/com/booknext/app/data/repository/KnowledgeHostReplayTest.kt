package com.booknext.app.data.repository

import com.booknext.app.ai.MiniJson
import com.booknext.app.ai.ChapterSourceClassifier
import com.booknext.app.ai.BookChapter
import com.booknext.app.data.local.db.KnowledgeTokenizer
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Test

/** 显式启用的主机诊断。SQLite 召回由离线驱动提供，查询和排序运行当前 Kotlin 实现。 */
class KnowledgeHostReplayTest {
    @Test fun replayProductionLexicalCode() {
        val directory = System.getenv("BOOKNEXT_HOST_REPLAY").orEmpty()
        assumeTrue(directory.isNotEmpty())
        val root = File(directory)
        val input = MiniJson.arr(MiniJson.parse(File(root, "host-input.json").readText()))!!
        val output = input.map { value ->
            val row = MiniJson.obj(value)!!
            val query = row["question"] as String
            val supplied = MiniJson.arr(row["candidates"])
            val hits = supplied.orEmpty().map { item ->
                val x = MiniJson.obj(item)!!
                KnowledgePassageStoredHit(
                    passageId = x["passageId"] as String, bookId = row["bookId"] as String,
                    stableChapterId = x["stableChapterId"] as String,
                    chapterIndex = (x["chapterIndex"] as Number).toInt(),
                    chapterTitle = "", sourceKind = com.booknext.app.ai.KnowledgeChapterSourceKind.BODY,
                    sourceHref = "", charStart = (x["charStart"] as Number).toInt(),
                    charEnd = (x["charEnd"] as Number).toInt(), score = 0.0,
                    original = x["original"] as String,
                )
            }
            val ordered = KnowledgeLexicalPlan.order(query, hits).map { it.passageId }
            assertEquals(ordered, KnowledgeLexicalPlan.order(query, hits).map { it.passageId })
            mapOf("id" to row["id"], "match" to KnowledgeLexicalPlan.match(query),
                "parts" to KnowledgeConditions.parts(query),
                "partMatches" to KnowledgeConditions.parts(query).map { KnowledgeLexicalPlan.match(it) },
                "ordered" to ordered, "tokens" to KnowledgeTokenizer.tokens(query))
        }
        File(root,"host-output.json").writeText(MiniJson.write(output))
        val titles = listOf("作者简介", "释名", "活着", "前言", "一 青衫磊落险峰行", "第 2 节")
        File(root,"classification.json").writeText(MiniJson.write(titles.associateWith {
            ChapterSourceClassifier.classify(BookChapter(2,it,"")).kind.name
        }))
    }
}
