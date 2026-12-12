package com.booknext.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 验证六书金标和当前设备上的真实正文完全对齐。
 *
 * 这一步只读书籍和正文，不建索引、不改知识库。后续所有检索实验都复用
 * [KnowledgeRetrievalGoldenSet]，避免每次重新挑题或猜章节。
 */
@RunWith(AndroidJUnit4::class)
class KnowledgeSixBookGoldenPreparationInstrumentedTest {
    @Test
    fun validatesSixBookGoldenSetAgainstImportedContent() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val entities = entry.books().observeAll().first()
        val content = entry.content()
        val chaptersByBook = HashMap<String, List<BookChapter>>()

        KnowledgeRetrievalGoldenSet.books.forEach { book ->
            val entity = entities.firstOrNull { it.bookId == book.bookId }
                ?: entities.firstOrNull { it.title.contains(book.titleMatch) }
                ?: error("没有找到测试书：${book.label}")
            assertEquals("${book.label} 的 bookId 已变化", book.bookId, entity.bookId)
            val chapters = content.load(book.bookId)
            assertTrue("${book.label} 没有正文", chapters.isNotEmpty())
            chaptersByBook[book.label] = chapters
            Log.i(
                TAG,
                "BOOK label=${book.label} tier=${book.tier} bookId=${book.bookId} " +
                    "chapters=${chapters.size} chars=${chapters.sumOf { it.text.length }}",
            )
        }

        val problems = ArrayList<String>()
        KnowledgeRetrievalGoldenSet.queries.forEach { query ->
            val chapters = chaptersByBook[query.bookLabel]
                ?: error("缺少测试书：${query.bookLabel}")
            if (query.expectedChapter != null && query.goldAnchor != null) {
                val chapter = chapters.firstOrNull { it.index == query.expectedChapter }
                if (chapter == null || !chapter.text.contains(query.goldAnchor)) {
                    val actual = chapters.filter { it.text.contains(query.goldAnchor) }.map { it.index }
                    problems += "${query.id} expected=${query.expectedChapter} actual=$actual anchor=${query.goldAnchor}"
                }
            }
            if (query.forbiddenChapter != null && query.forbiddenAnchor != null) {
                val chapter = chapters.firstOrNull {
                    it.index == query.forbiddenChapter && it.text.contains(query.forbiddenAnchor)
                }
                val actual = chapters.filter { it.text.contains(query.forbiddenAnchor) }.map { it.index }
                if (chapter == null || (query.visibleThrough ?: -1) >= chapter.index) {
                    problems += "${query.id} forbidden=${query.forbiddenChapter} " +
                        "actual=$actual visible=${query.visibleThrough}"
                }
            }
            Log.i(
                TAG,
                "QUERY id=${query.id} book=${query.bookLabel} kind=${query.kind} " +
                    "expected=${query.expectedChapter} visible=${query.visibleThrough} " +
                    "forbidden=${query.forbiddenChapter} text=${query.query}",
            )
        }
        assertTrue("金标锚点与正文不一致：\n" + problems.joinToString("\n"), problems.isEmpty())

        assertEquals(6, KnowledgeRetrievalGoldenSet.books.size)
        assertEquals(36, KnowledgeRetrievalGoldenSet.queries.size)
        GoldenBookTier.entries.forEach { tier ->
            assertEquals(
                "$tier 应包含两本书",
                2,
                KnowledgeRetrievalGoldenSet.books.count { it.tier == tier },
            )
            val queryCount = KnowledgeRetrievalGoldenSet.books
                .filter { it.tier == tier }
                .sumOf { book -> KnowledgeRetrievalGoldenSet.queries.count { it.bookLabel == book.label } }
            assertEquals("${tier} 题数不正确", 12, queryCount)
        }
        GoldenQueryKind.entries.forEach { kind ->
            assertEquals(
                "$kind 应覆盖六本书各一题",
                6,
                KnowledgeRetrievalGoldenSet.queries.count { it.kind == kind },
            )
        }
    }

    private companion object {
        const val TAG = "BookNextGoldenPrep"
    }
}
