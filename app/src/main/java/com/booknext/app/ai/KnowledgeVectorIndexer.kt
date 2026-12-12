package com.booknext.app.ai

import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.repository.KnowledgeVectorChapterChunk
import com.booknext.app.data.repository.KnowledgeVectorRecord
import com.booknext.app.data.repository.KnowledgeVectorStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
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
        val modelKey = settings.fingerprint(model)
        val identityByIndex = identities.associateBy { it.chapterIndex }
        val parentPassages = ArrayList<KnowledgePassage>()
        chapters.sortedBy { it.index }.forEach { chapter ->
            val identity = identityByIndex[chapter.index] ?: return@forEach
            val source = ChapterSourceClassifier.classify(chapter)
            if (source.kind != KnowledgeChapterSourceKind.BODY &&
                source.kind != KnowledgeChapterSourceKind.UNKNOWN
            ) {
                return@forEach
            }
            KnowledgePassageChunker.split(chapter, identity, source.kind).forEach { passage ->
                parentPassages += passage
            }
        }
        if (parentPassages.isEmpty()) {
            vectorStore.deleteBook(bookId)
            return@withContext 0
        }
        val contextTokens = settings.contextTokensFor(model)
        val hardTokens = (contextTokens * 0.90).roundToInt().coerceIn(1, contextTokens)
        val targetTokens = (contextTokens * 0.70).roundToInt().coerceIn(1, hardTokens)
        val budget = KnowledgeEmbeddingChunker.Budget(
            targetTokens = targetTokens,
            hardTokens = hardTokens,
        )
        val planned = ArrayList<Pair<KnowledgePassage, KnowledgeEmbeddingChunker.Chunk>>()
        parentPassages.forEach { passage ->
            KnowledgeEmbeddingChunker.split(
                passage = passage,
                budget = budget,
                countTokens = { text -> embedding.countTokens(text) },
            ).forEach { chunk ->
                planned += passage to chunk
            }
        }
        if (planned.isEmpty()) {
            vectorStore.deleteBook(bookId)
            return@withContext 0
        }
        val expectedByChapter = planned
            .groupBy { (passage, _) -> passage.stableChapterId }
            .mapValues { (_, values) ->
                values.map { (_, chunk) ->
                    KnowledgeVectorChapterChunk(
                        vectorId = chunk.vectorId,
                        contentHash = chunk.contentHash,
                        charStart = chunk.charStart,
                        charEnd = chunk.charEnd,
                    )
                }.toSet()
            }
        val existingByChapter = vectorStore.chapterChunks(
            bookId = bookId,
            modelId = modelKey,
            dimensions = model.dimensions,
        )
        val changedChapters = (
            expectedByChapter.keys - existingByChapter.keys +
                existingByChapter.filter { (chapterId, chunks) ->
                    expectedByChapter[chapterId] != chunks
                }.keys
            ).toSet()
        if (changedChapters.isEmpty()) return@withContext 0
        val changedPlanned = planned.filter { (passage, _) ->
            passage.stableChapterId in changedChapters
        }
        val total = changedPlanned.size
        onProgress?.invoke(0, total)
        val records = changedPlanned.mapIndexed { index, (passage, chunk) ->
            val vector = embedding.embed(chunk.text)
            onProgress?.invoke(index + 1, total)
            KnowledgeVectorRecord(
                vectorId = chunk.vectorId,
                passageId = passage.passageId,
                stableChapterId = passage.stableChapterId,
                chapterIndex = passage.chapterIndex,
                modelId = modelKey,
                dimensions = model.dimensions,
                contentHash = chunk.contentHash,
                charStart = chunk.charStart,
                charEnd = chunk.charEnd,
                tokenCount = chunk.tokenCount,
                embedding = vector,
            )
        }
        vectorStore.replaceChapters(
            bookId = bookId,
            modelId = modelKey,
            dimensions = model.dimensions,
            stableChapterIds = changedChapters,
            records = records,
        )
    }

    suspend fun deleteBook(bookId: String) = vectorStore.deleteBook(bookId)
}
