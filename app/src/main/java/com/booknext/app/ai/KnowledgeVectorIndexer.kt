package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.repository.KnowledgeVectorRecord
import com.booknext.app.data.repository.KnowledgeVectorStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 将书籍 passage 逐段编码为向量。
 *
 * 索引失败只记录；FTS 和原文 passage 仍然是可用底座。模型切换后使用
 * modelId/dimensions 作为元数据，查询不会误用旧模型向量。
 */
@Singleton
class KnowledgeVectorIndexer @Inject constructor(
    private val vectorStore: KnowledgeVectorStore,
    private val embedding: LocalVectorEmbeddingService,
    private val settings: VectorSettings,
) {
    suspend fun indexBook(
        bookId: String,
        chapters: List<BookChapter>,
        identities: List<ChapterIdentityEntity>,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): Int = withContext(Dispatchers.IO) {
        if (!settings.enabled.value || chapters.isEmpty()) return@withContext 0
        val model = VectorModels.byId(settings.modelId.value) ?: return@withContext 0
        val identityByIndex = identities.associateBy { it.chapterIndex }
        val planned = ArrayList<KnowledgePassage>()
        chapters.sortedBy { it.index }.forEach { chapter ->
            val identity = identityByIndex[chapter.index] ?: return@forEach
            val source = ChapterSourceClassifier.classify(chapter)
            if (source.kind != KnowledgeChapterSourceKind.BODY &&
                source.kind != KnowledgeChapterSourceKind.UNKNOWN
            ) {
                return@forEach
            }
            KnowledgePassageChunker.split(chapter, identity, source.kind).forEach { passage ->
                planned += passage
            }
        }
        if (planned.isEmpty()) {
            vectorStore.deleteBook(bookId)
            return@withContext 0
        }
        if (vectorStore.isCurrent(bookId, model.id, model.dimensions, planned.map { it.passageId }.toSet())) {
            return@withContext 0
        }
        val total = planned.size
        onProgress?.invoke(0, total)
        val records = planned.mapIndexed { index, passage ->
            val vector = embedding.embed(passage.text)
            onProgress?.invoke(index + 1, total)
            KnowledgeVectorRecord(
                passageId = passage.passageId,
                stableChapterId = passage.stableChapterId,
                chapterIndex = passage.chapterIndex,
                modelId = model.id,
                dimensions = model.dimensions,
                contentHash = passage.contentHash,
                embedding = vector,
            )
        }
        vectorStore.indexBook(bookId, records)
    }

    suspend fun deleteBook(bookId: String) = vectorStore.deleteBook(bookId)
}
