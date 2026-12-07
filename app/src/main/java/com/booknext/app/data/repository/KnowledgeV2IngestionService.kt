package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.KnowledgeBlockPlan
import com.booknext.app.ai.KnowledgeChunkExtractor
import com.booknext.app.ai.LayerSummarizer
import com.booknext.app.ai.TextGenerator
import com.booknext.app.data.local.db.KnowledgeBlockKind
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeBlockStatus
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.ai.ChapterIdentityPlanner
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KnowledgeV2IngestionService @Inject constructor(
    private val writer: KnowledgeV2Writer,
    private val stateDao: KnowledgeBuildStateDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val legacy: ChapterKnowledgeRepository,
    private val searchIndexer: KnowledgeSearchIndexer,
    private val eventDao: KnowledgeEventGraphDao,
) {
    data class BlockResult(
        val done: Set<Int>,
        val failed: Set<Int>,
        val error: String? = null,
    )

    suspend fun coveredChapterIndices(bookId: String): Set<Int> =
        eventDao.factsVisibleAt(bookId, Int.MAX_VALUE)
            .asSequence()
            .filter { it.factType == "SUMMARY" && it.knowledgeType != "LEGACY_UNVERIFIED" }
            .map { it.chapterIndex }
            .toSet()

    suspend fun staleBlockIndices(bookId: String): Set<Int> =
        dependencyDao.staleBlocks(bookId).map { it.blockIndex }.toSet()

    suspend fun ingest(
        bookId: String,
        title: String,
        author: String,
        block: KnowledgeBlockPlan,
        generator: TextGenerator,
        includeBlockSummary: Boolean = true,
    ): BlockResult {
        val batchLimit = if (generator.label.contains("本机") ||
            generator.label.contains("Gemma", ignoreCase = true) ||
            generator.label.contains("Qwen", ignoreCase = true)
        ) 3 else 8
        if (block.chapters.size > batchLimit) {
            val parts = block.chapters.chunked(batchLimit)
            val done = LinkedHashSet<Int>()
            val failed = LinkedHashSet<Int>()
            val errors = ArrayList<String>()
            parts.forEach { part ->
                val result = ingest(
                    bookId, title, author, block.copy(chapters = part), generator,
                    includeBlockSummary = false,
                )
                done += result.done
                failed += result.failed
                result.error?.takeIf { it.isNotBlank() }?.let(errors::add)
            }
            val aggregateError = if (failed.isEmpty()) {
                aggregateBlock(bookId, title, author, block, generator, done)
            } else null
            return BlockResult(done, failed, (errors + listOfNotNull(aggregateError)).joinToString("；").ifBlank { null })
        }
        val identities = stateDao.identitiesFor(bookId).associateBy { it.chapterIndex }
        val direct = KnowledgeChunkExtractor.extract(
            generator = generator,
            title = title,
            author = author,
            chapters = block.chapters,
            includeBlockSummary = includeBlockSummary,
        )
        if (!direct.failed && direct.draft != null) {
            val written = writer.writeBlock(
                bookId = bookId,
                model = generator.label,
                identities = identities,
                draft = direct.draft,
                blockIndex = block.blockIndex,
                blockStart = block.startChapterIndex,
                blockEnd = block.endChapterIndex,
                blockSummary = if (includeBlockSummary) direct.draft.blockSummary else null,
                blockKind = KnowledgeBlockKind.DIRECT.name,
            )
            return if (written.ok) {
                val blockError = if (includeBlockSummary && direct.draft.blockSummary.isNullOrBlank()) {
                    aggregateBlock(bookId, title, author, block, generator, block.chapters.map { it.index }.toSet())
                } else null
                BlockResult(block.chapters.map { it.index }.toSet(), emptySet(), blockError)
            } else {
                BlockResult(emptySet(), block.chapters.map { it.index }.toSet(), written.message)
            }
        }
        if (direct.formatMismatch) {
            // 模型完全不支持 V2 标签时直接交给 scheduler 的逐章旧格式兜底，避免递归拆成大量无效调用。
            return BlockResult(emptySet(), block.chapters.map { it.index }.toSet(), direct.errorMessage)
        }
        if (block.chapters.size == 1) {
            return BlockResult(emptySet(), setOf(block.chapters.single().index), direct.errorMessage ?: "分块抽取失败")
        }

        // 块内拆半；每一半仍不得跨块。成功的半块只写逐章知识，块摘要等两半都成功后再聚合。
        val mid = block.chapters.size / 2
        val left = ingest(bookId, title, author, block.copy(chapters = block.chapters.take(mid)), generator, includeBlockSummary = false)
        val right = ingest(bookId, title, author, block.copy(chapters = block.chapters.drop(mid)), generator, includeBlockSummary = false)
        val done = left.done + right.done
        val failed = left.failed + right.failed
        val aggregateError = if (failed.isEmpty()) {
            aggregateBlock(bookId, title, author, block, generator, done)
        } else null
        return BlockResult(done, failed, listOfNotNull(left.error, right.error, aggregateError).joinToString("；").ifBlank { null })
    }

    private suspend fun aggregateBlock(
        bookId: String,
        title: String,
        author: String,
        block: KnowledgeBlockPlan,
        generator: TextGenerator,
        done: Set<Int>,
    ): String? {
        if (!done.containsAll(block.chapters.map { it.index })) return null
        val summaries = legacy.summariesFor(bookId)
            .filter { it.chapterIndex in block.startChapterIndex..block.endChapterIndex }
            .sortedBy { it.chapterIndex }
            .map { "第${it.chapterIndex + 1}章" to it.summary }
        if (summaries.isEmpty()) return null
        val result = LayerSummarizer.summarize(
            generator,
            title,
            author,
            "第${block.startChapterIndex + 1}~${block.endChapterIndex + 1}章",
            summaries,
        )
        if (result.failed) return result.errorMessage ?: "块摘要生成失败"
        val blockEntity = KnowledgeBlockEntity(
                blockId = "v2_" + ChapterIdentityPlanner.sha256("block\u0000$bookId\u0000${block.blockIndex}").take(28),
                bookId = bookId,
                blockIndex = block.blockIndex,
                startChapter = block.startChapterIndex,
                endChapter = block.endChapterIndex,
                summary = result.summary,
                kind = KnowledgeBlockKind.AGGREGATED.name,
                status = KnowledgeBlockStatus.COMPLETED.name,
                promptVersion = ChapterExtractor.PROMPT_VERSION,
                schemaVersion = ChapterExtractor.SCHEMA_VERSION,
                model = generator.label,
            )
        dependencyDao.upsertBlock(blockEntity)
        searchIndexer.replaceBlock(blockEntity)
        return null
    }
}
