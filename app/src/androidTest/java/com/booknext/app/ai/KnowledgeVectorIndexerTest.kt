package com.booknext.app.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.repository.KnowledgeVectorStore
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeVectorIndexerTest {
    @Test
    fun indexesAChapterAndFindsSemanticallySimilarPassage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelStore = VectorModelStore(context)
        val model = VectorModels.BGE_SMALL_ZH
        assertTrue(modelStore.isReady(model))
        val settings = VectorSettings(context)
        settings.selectModel(model)
        settings.setEnabled(true)
        val vectorStore = KnowledgeVectorStore(context)
        val embedding = LocalVectorEmbeddingService(modelStore, settings)
        val indexer = KnowledgeVectorIndexer(vectorStore, embedding, settings)
        val bookId = "vector-indexer-test"
        val chapters = listOf(
            BookChapter(0, "第一章", "工作组在村里调查粮食和土地情况。".repeat(30), "c0.xhtml"),
            BookChapter(1, "第二章", "四姑娘和许茂讨论女儿的婚事。".repeat(30), "c1.xhtml"),
        )
        val identities = chapters.map { chapter ->
            ChapterIdentityEntity(
                bookId = bookId,
                stableChapterId = "stable-${chapter.index}",
                chapterIndex = chapter.index,
                title = chapter.title,
                normalizedContentHash = "hash-${chapter.index}",
                normalizedCharCount = chapter.text.length,
                sourceHref = chapter.href,
                charStart = 0,
                charEnd = chapter.text.length.toLong(),
            )
        }
        kotlinx.coroutines.runBlocking {
            vectorStore.deleteBook(bookId)
            val progress = mutableListOf<Pair<Int, Int>>()
            val first = indexer.indexBook(bookId, chapters, identities) { done, total ->
                progress += done to total
            }
            assertTrue(first > 0)
            assertTrue(progress.isNotEmpty())
            assertTrue(progress.last().first == progress.last().second)
            assertTrue(indexer.indexBook(bookId, chapters, identities) == 0)
            val query = embedding.embedQuery("基层干部进村核查生产情况")
            val hits = vectorStore.search(
                bookId = bookId,
                modelId = settings.fingerprint(model),
                dimensions = model.dimensions,
                query = query,
                maxVisibleChapterIndex = 10,
                limit = 3,
            )
            assertTrue(hits.isNotEmpty())
            assertTrue(hits.any { it.chapterIndex == 0 })
            vectorStore.deleteBook(bookId)
        }
        embedding.release()
    }
}
