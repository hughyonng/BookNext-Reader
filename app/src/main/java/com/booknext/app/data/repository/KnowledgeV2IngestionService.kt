package com.booknext.app.data.repository

import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.ChapterExtractor
import com.booknext.app.ai.ExtractPrompts
import com.booknext.app.ai.KnowledgeBlockPlan
import com.booknext.app.ai.KnowledgeBlockPlanner
import com.booknext.app.ai.KnowledgeBatchPolicy
import com.booknext.app.ai.KnowledgeBatchPlanner
import com.booknext.app.ai.KnowledgeChunkExtractor
import com.booknext.app.ai.KnowledgeChunkPrompts
import com.booknext.app.ai.KnowledgeChapterDraft
import com.booknext.app.ai.KnowledgeEventConfirmationPolicy
import com.booknext.app.ai.KnowledgeEventDensityPolicy
import com.booknext.app.ai.KnowledgeEventRefiner
import com.booknext.app.ai.KnowledgeCallFailure
import com.booknext.app.ai.KnowledgeCoverageTarget
import com.booknext.app.ai.KnowledgeExtractionCompletion
import com.booknext.app.ai.KnowledgeFailureAction
import com.booknext.app.ai.KnowledgeLocalFallbackAdapter
import com.booknext.app.ai.KnowledgeLocalPass
import com.booknext.app.ai.KnowledgeLocalPassMerger
import com.booknext.app.ai.KnowledgeNarratorIdentity
import com.booknext.app.ai.KnowledgeNarratorProbe
import com.booknext.app.ai.KnowledgeProgressFormat
import com.booknext.app.ai.KnowledgeRetryPolicy
import com.booknext.app.ai.TextGenerator
import com.booknext.app.data.local.db.KnowledgeBlockKind
import com.booknext.app.data.local.db.ChapterIdentityEntity
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeBlockEntity
import com.booknext.app.data.local.db.KnowledgeDependencyEntity
import com.booknext.app.data.local.db.KnowledgeBlockStatus
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptMode
import com.booknext.app.data.local.db.KnowledgeLocalPassDao
import com.booknext.app.data.local.db.KnowledgeLocalPassEntity
import com.booknext.app.data.local.db.KnowledgeType
import com.booknext.app.ai.ChapterIdentityPlanner
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.ConcurrentHashMap

@Singleton
class KnowledgeV2IngestionService @Inject constructor(
    private val writer: KnowledgeV2Writer,
    private val stateDao: KnowledgeBuildStateDao,
    private val dependencyDao: KnowledgeDependencyDao,
    private val searchIndexer: KnowledgeSearchIndexer,
    private val eventDao: KnowledgeEventGraphDao,
    private val localPassDao: KnowledgeLocalPassDao,
    private val attemptRecorder: KnowledgeExtractionAttemptRecorder,
) {
    private data class NarratorCacheEntry(
        val fingerprint: String,
        val narrator: KnowledgeNarratorIdentity?,
    )
    private val narratorCache = ConcurrentHashMap<String, NarratorCacheEntry>()

    data class BlockResult(
        val done: Set<Int>,
        val failed: Set<Int>,
        val error: String? = null,
        val systemicFailures: Int = 0,
    )

    suspend fun coveredChapterIndices(
        bookId: String,
        target: KnowledgeCoverageTarget = KnowledgeCoverageTarget.BASIC,
    ): Set<Int> = when (target) {
        KnowledgeCoverageTarget.BASIC -> eventDao.basicSummaryChapterIndices(bookId).toSet()
        KnowledgeCoverageTarget.FULL_V2 ->
            eventDao.fullV2SummaryChapterIndices(bookId).toSet()
    }

    suspend fun coveredChapterCount(
        bookId: String,
        target: KnowledgeCoverageTarget = KnowledgeCoverageTarget.BASIC,
    ): Int = coveredChapterIndices(bookId, target).size

    suspend fun integritySummary(bookId: String): String {
        val issues = eventDao.integrityIssues(bookId)
        val aliases = eventDao.ambiguousAliases(bookId)
        return "关联或证据异常 $issues 项，歧义别名 $aliases 组，检索质量未验收"
    }

    suspend fun completedBlockCount(bookId: String): Int = dependencyDao.completedBlockCount(bookId)

    suspend fun staleBlockIndices(bookId: String): Set<Int> =
        dependencyDao.staleBlocks(bookId).map { it.blockIndex }.toSet()

    /** 旧版或旧块大小切出的块可能和当前边界不一致；只标 STALE，不重抽章节。 */
    suspend fun markMisalignedBlocksStale(bookId: String, blockSize: Int) {
        val now = System.currentTimeMillis()
        val size = blockSize.coerceAtLeast(1)
        dependencyDao.blocksFor(bookId)
            .filter {
                it.startChapter / size != it.blockIndex ||
                    it.endChapter - it.startChapter + 1 > size
            }
            .forEach { block ->
                if (block.status != KnowledgeBlockStatus.STALE.name) {
                    dependencyDao.upsertBlock(
                        block.copy(status = KnowledgeBlockStatus.STALE.name, updatedAt = now),
                    )
                }
            }
    }

    suspend fun ingest(
        bookId: String,
        title: String,
        author: String,
        block: KnowledgeBlockPlan,
        generator: TextGenerator,
        includeBlockSummary: Boolean = true,
        onBatchStart: suspend (List<BookChapter>) -> Unit = {},
        attempt: Int = 1,
        forceEvents: Boolean = false,
        multiPass: Boolean = generator.isLocal && forceEvents,
        narratorProbeChapters: List<BookChapter> = emptyList(),
    ): BlockResult {
        val narrator = if (forceEvents) {
            narratorFor(
                bookId = bookId,
                title = title,
                author = author,
                chapters = narratorProbeChapters.ifEmpty { block.chapters },
                generator = generator,
            )
        } else {
            null
        }
        if (forceEvents && multiPass) {
            val identities = stateDao.identitiesFor(bookId).associateBy { it.chapterIndex }
            suspend fun chapterResult(chapter: BookChapter): BlockResult = ingestMultiPassChapter(
                bookId = bookId,
                title = title,
                author = author,
                block = block,
                chapter = chapter,
                identity = identities[chapter.index],
                generator = generator,
                narrator = narrator,
                onBatchStart = onBatchStart,
            )
            val concurrency = if (generator.isLocal) {
                1
            } else {
                generator.knowledgeConcurrency.coerceIn(1, block.chapters.size)
            }
            val results = if (concurrency == 1) {
                block.chapters.map { chapterResult(it) }
            } else coroutineScope {
                val permits = Semaphore(concurrency)
                block.chapters.map { chapter ->
                    async {
                        permits.withPermit { chapterResult(chapter) }
                    }
                }.awaitAll()
            }
            return mergeResults(block, results)
        }
        val maxInputChars = KnowledgeBatchPlanner.inputCharBudget(generator)
        val parts = KnowledgeBatchPlanner.balancedBatches(
            chapters = block.chapters,
            maxChapters = KnowledgeBatchPolicy.sizeFor(generator),
            maxInputChars = maxInputChars,
        )
        if (parts.size > 1) {
            val concurrency = generator.knowledgeConcurrency.coerceIn(1, parts.size)
            val results = if (concurrency == 1) {
                parts.map { part ->
                    ingest(
                        bookId, title, author, block.copy(chapters = part), generator,
                        includeBlockSummary = false, onBatchStart = onBatchStart, attempt = attempt,
                        forceEvents = forceEvents, multiPass = multiPass,
                        narratorProbeChapters = narratorProbeChapters,
                    )
                }
            } else coroutineScope {
                // 在线服务受控并发；写入仍由 Room 事务串行。本机模型继续单路，避免显存和上下文互相踩踏。
                val permits = Semaphore(concurrency)
                parts.map { part ->
                    async {
                        permits.withPermit {
                            ingest(
                                bookId, title, author, block.copy(chapters = part), generator,
                                includeBlockSummary = false, onBatchStart = onBatchStart, attempt = attempt,
                                forceEvents = forceEvents, multiPass = multiPass,
                                narratorProbeChapters = narratorProbeChapters,
                            )
                        }
                    }
                }.awaitAll()
            }
            return mergeResults(block, results)
        }
        onBatchStart(block.chapters)
        val identities = stateDao.identitiesFor(bookId).associateBy { it.chapterIndex }
        val directStartedAt = System.currentTimeMillis()
        var direct = try {
            KnowledgeChunkExtractor.extract(
                perChapter = segmentCheckpoints(bookId, block.chapters, identities, generator, title, author, forceEvents),
                generator = generator,
                title = title,
                author = author,
                chapters = block.chapters,
                includeBlockSummary = includeBlockSummary,
                attempt = attempt,
                forceEvents = forceEvents,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            attemptRecorder.recordUnexpectedFailure(
                bookId = bookId,
                chapters = block.chapters,
                identities = identities,
                model = generator.label,
                mode = KnowledgeExtractionAttemptMode.DIRECT,
                passIndex = 0,
                promptVersion = KnowledgeChunkPrompts.PROMPT_VERSION,
                schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
                startedAt = directStartedAt,
                failure = KnowledgeRetryPolicy.classify(error),
            )
            throw error
        }
        attemptRecorder.recordResult(
            bookId = bookId,
            chapters = block.chapters,
            identities = identities,
            model = generator.label,
            mode = KnowledgeExtractionAttemptMode.DIRECT,
            passIndex = 0,
            promptVersion = KnowledgeChunkPrompts.PROMPT_VERSION,
            schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
            startedAt = directStartedAt,
            result = direct,
        )
        direct = refineFlaggedEvents(
            bookId = bookId,
            title = title,
            block = block,
            generator = generator,
            identities = identities,
            attempt = attempt,
            result = direct,
        )
        direct = confirmPendingEvents(
            bookId = bookId,
            generator = generator,
            title = title,
            author = author,
            chapters = block.chapters,
            identities = identities,
            model = generator.label,
            promptVersion = KnowledgeChunkPrompts.PROMPT_VERSION,
            schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
            attempt = attempt,
            result = direct,
        )
        val expected = block.chapters.map { it.index }.toSet()
        if (direct.draft != null) {
            val failedChapterIds = direct.failedChapterIds.intersect(expected)
            val validChapters = direct.draft.chapters.filter {
                it.chapterIndex in expected && it.chapterIndex !in failedChapterIds &&
                    direct.chapterStates[it.chapterIndex]?.countsAsComplete == true
            }
            if (validChapters.isNotEmpty()) {
                val coversWholeBlock = expected.containsAll(
                    (block.startChapterIndex..block.endChapterIndex).toSet(),
                )
                val writableSummary = direct.draft.blockSummary.takeIf {
                    includeBlockSummary && coversWholeBlock && direct.failedChapterIds.isEmpty() && !direct.failed
                }
                val writableDraft = direct.draft.copy(
                    chapters = validChapters,
                    blockSummary = writableSummary,
                )
                val written = writer.writeBlock(
                    bookId = bookId,
                    model = generator.label,
                    identities = identities,
                    draft = writableDraft,
                    blockIndex = block.blockIndex,
                    blockStart = block.startChapterIndex,
                    blockEnd = block.endChapterIndex,
                    blockSummary = writableSummary,
                    chapterSources = block.chapters.associate { it.index to it.text },
                    blockKind = KnowledgeBlockKind.DIRECT.name,
                    narrator = narrator,
                    summaryKnowledgeType = if (generator.isLocal && !forceEvents) {
                        KnowledgeType.LOCAL_FALLBACK.name
                    } else {
                        KnowledgeType.EXPLICIT.name
                    },
                )
                if (!written.ok) {
                    return BlockResult(emptySet(), expected, written.message)
                }
                val done = validChapters.map { it.chapterIndex }.toSet()
                val retryChapters = block.chapters.filter { it.index !in done }
                if (retryChapters.isEmpty()) {
                    return BlockResult(done, emptySet(), direct.errorMessage)
                }
                val retried = ingest(
                    bookId, title, author, block.copy(chapters = retryChapters), generator,
                    includeBlockSummary = false, onBatchStart = onBatchStart, attempt = attempt + 1,
                    forceEvents = forceEvents, multiPass = multiPass,
                    narratorProbeChapters = narratorProbeChapters,
                )
                return BlockResult(
                    done = done + retried.done,
                    failed = retried.failed,
                    error = listOfNotNull(direct.errorMessage, retried.error)
                        .distinct().joinToString("；").ifBlank { null },
                    systemicFailures = retried.systemicFailures,
                )
            }
        }
        val rawAction = KnowledgeRetryPolicy.action(
            failure = direct.failureType,
            attempt = attempt,
            hasFailedChapters = direct.failedChapterIds.isNotEmpty(),
        )
        // 走到这里说明整批没有一章通过：RETRY_FAILED_CHAPTERS 等同整批重试；
        // 重试用完且批里不止一章时拆批，单章失败才交给旧版兜底。
        val action = if (rawAction == KnowledgeFailureAction.RETRY_FAILED_CHAPTERS) {
            KnowledgeRetryPolicy.allFailedAction(attempt, block.chapters.size)
        } else rawAction
        if (attempt >= KnowledgeRetryPolicy.MAX_CHAPTER_ATTEMPTS && action != KnowledgeFailureAction.WRITE) {
            return BlockResult(
                emptySet(),
                expected,
                direct.errorMessage ?: "章节重试次数已达上限",
                systemicFailures = systemicFailureCount(direct.failureType, attempt),
            )
        }
        if (action == KnowledgeFailureAction.RETRY_SAME_BATCH) {
            delay(KnowledgeRetryPolicy.retryDelayMs(attempt, direct.failureType))
            return ingest(
                bookId, title, author, block, generator, includeBlockSummary,
                onBatchStart, attempt + 1, forceEvents, multiPass,
                narratorProbeChapters,
            )
        }
        if (action == KnowledgeFailureAction.SPLIT_BATCH && block.chapters.size > 1) {
            val mid = block.chapters.size / 2
            return mergeResults(block, listOf(
                ingest(
                    bookId, title, author, block.copy(chapters = block.chapters.take(mid)), generator,
                    false, onBatchStart, attempt + 1, forceEvents, multiPass,
                    narratorProbeChapters,
                ),
                ingest(
                    bookId, title, author, block.copy(chapters = block.chapters.drop(mid)), generator,
                    false, onBatchStart, attempt + 1, forceEvents, multiPass,
                    narratorProbeChapters,
                ),
            ))
        }
        return BlockResult(
            emptySet(),
            expected,
            direct.errorMessage ?: "分块抽取失败",
            systemicFailures = systemicFailureCount(direct.failureType, attempt),
        )
    }

    private suspend fun narratorFor(
        bookId: String,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        generator: TextGenerator,
    ): KnowledgeNarratorIdentity? {
        val probeChapters = chapters.asSequence().filter {
            com.booknext.app.ai.ChapterSourcePolicy.isKnowledgeIndexable(
                com.booknext.app.ai.ChapterSourceClassifier.classify(it).kind)
        }.take(3).toList()
        val fingerprint = KnowledgeNarratorProbe.fingerprint(generator.cacheTag, probeChapters)
        narratorCache[bookId]?.takeIf { it.fingerprint == fingerprint }?.let { return it.narrator }
        val outcome = runCatching {
            KnowledgeNarratorProbe.detectOutcome(
                generator = generator,
                title = title,
                author = author,
                chapters = probeChapters,
            )
        }.getOrNull()
        if (outcome?.definitive == true) {
            narratorCache[bookId] = NarratorCacheEntry(fingerprint, outcome.narrator)
        } else {
            narratorCache.remove(bookId)
        }
        return outcome?.narrator
    }

    /**
     * 速度模式（本机模型和在线小模型共用）固定一章三遍：
     * 1. 摘要 + 主要人物；2. 地点、势力、物品、别名和漏人物；3. 带原文锚点的事件。
     *
     * 每遍成功后保存校验过的结构化断点及原始响应；三遍齐全才合并写入正式知识表。
     */
    private suspend fun ingestMultiPassChapter(
        bookId: String,
        title: String,
        author: String,
        block: KnowledgeBlockPlan,
        chapter: BookChapter,
        identity: com.booknext.app.data.local.db.ChapterIdentityEntity?,
        generator: TextGenerator,
        narrator: KnowledgeNarratorIdentity?,
        onBatchStart: suspend (List<BookChapter>) -> Unit,
    ): BlockResult {
        val chapterIdentity = identity ?: return BlockResult(
                emptySet(),
                setOf(chapter.index),
                "缺少章节身份：${chapter.index}",
            )
        val contentHash = chapterIdentity.normalizedContentHash.ifBlank {
            ChapterIdentityPlanner.sha256(ChapterIdentityPlanner.normalizeForIdentity(chapter.text))
        }
        val cached = localPassDao.passesFor(bookId, chapterIdentity.stableChapterId, contentHash)
            .filter { it.promptVersion == KnowledgeLocalPass.PROMPT_VERSION }
            .associateBy { it.passIndex }.toMutableMap()
        val drafts = ArrayList<KnowledgeChapterDraft>()
        var knownCharacters = emptyList<String>()

        for (pass in KnowledgeLocalPass.ordered()) {
            val plan = com.booknext.app.ai.KnowledgeChapterSegmenter.plan(chapter, generator)
            val dependency = ChapterIdentityPlanner.sha256(com.booknext.app.ai.MiniJson.write(listOf(
                "structured-v1", chapter.index, chapter.title, title, author, generator.cacheTag,
                KnowledgeChunkPrompts.SCHEMA_VERSION, KnowledgeChunkPrompts.PROMPT_VERSION,
                plan.segmentStarts, plan.segments.map { ChapterIdentityPlanner.sha256(it.text) },
                drafts.map { KnowledgePassCheckpoint.encode(it) },
            )))
            val checkpoints = KnowledgePassCheckpoint(localPassDao, cached, KnowledgeLocalPassEntity(
                bookId, chapterIdentity.stableChapterId, chapter.index, pass.index, contentHash,
                "", generator.label, KnowledgeLocalPass.PROMPT_VERSION,
            ), dependency)
            val existingDraft = checkpoints.read(-1, chapter)
            val draft = if (existingDraft != null) {
                existingDraft
            } else {
                onBatchStart(listOf(chapter))
                val result = extractLocalPassWithRetry(
                    bookId = bookId,
                    generator = generator,
                    title = title,
                    author = author,
                    chapter = chapter,
                    identity = chapterIdentity,
                    pass = pass,
                    knownCharacters = knownCharacters,
                    checkpoints = checkpoints,
                )
                val extracted = result.draft?.chapters?.firstOrNull { it.chapterIndex == chapter.index }
                if (result.failed || extracted == null) {
                    return BlockResult(
                        done = emptySet(),
                        failed = setOf(chapter.index),
                        error = result.errorMessage ?: "第 ${chapter.index + 1} 章${pass.label}失败",
                        systemicFailures = systemicFailureCount(
                            result.failureType,
                            KnowledgeRetryPolicy.MAX_TRANSIENT_ATTEMPTS,
                        ),
                    )
                }
                checkpoints.save(-1, extracted, result.raw)
                extracted
            }
            drafts += draft
            if (pass != KnowledgeLocalPass.EVENTS) {
                knownCharacters = drafts.flatMap { it.characters }.flatMap { listOf(it.name) + it.aliases }
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
            }
        }

        val merged = KnowledgeLocalPassMerger.merge(drafts)
        val written = writer.writeBlock(
            bookId = bookId,
            model = generator.label,
            identities = mapOf(chapter.index to chapterIdentity),
            draft = com.booknext.app.ai.KnowledgeChunkDraft(
                blockSummary = null,
                chapters = listOf(merged),
            ),
            blockIndex = block.blockIndex,
            blockStart = block.startChapterIndex,
            blockEnd = block.endChapterIndex,
            blockSummary = null,
            chapterSources = mapOf(chapter.index to chapter.text),
            narrator = narrator,
            summaryKnowledgeType = KnowledgeType.EXPLICIT.name,
        )
        if (!written.ok) {
            return BlockResult(emptySet(), setOf(chapter.index), written.message)
        }
        return BlockResult(setOf(chapter.index), emptySet())
    }

    private suspend fun segmentCheckpoints(
        bookId: String,
        chapters: List<BookChapter>,
        identities: Map<Int, com.booknext.app.data.local.db.ChapterIdentityEntity>,
        generator: TextGenerator,
        title: String,
        author: String,
        forceEvents: Boolean,
    ): Map<Int, KnowledgePassCheckpoint> {
        val output = mutableMapOf<Int, KnowledgePassCheckpoint>()
        for (chapter in chapters) {
            val identity = identities[chapter.index] ?: continue
            val plan = com.booknext.app.ai.KnowledgeChapterSegmenter.plan(chapter, generator)
            if (!plan.requiresSplit) continue
            val hash = ChapterIdentityPlanner.sha256(chapter.text)
            val key = ChapterIdentityPlanner.sha256(com.booknext.app.ai.MiniJson.write(listOf(
                "direct-v1", hash, title, author, chapter.title, generator.cacheTag, generator.isLocal, forceEvents,
                KnowledgeChunkPrompts.PROMPT_VERSION, KnowledgeChunkPrompts.SCHEMA_VERSION, plan.segmentStarts,
            )))
            val rows = localPassDao.passesFor(bookId, identity.stableChapterId, hash)
                .associateBy { it.passIndex }.toMutableMap()
            output[chapter.index] = KnowledgePassCheckpoint(localPassDao, rows, KnowledgeLocalPassEntity(
                bookId, identity.stableChapterId, chapter.index, 4, hash, "", generator.label,
                KnowledgeChunkPrompts.PROMPT_VERSION,
            ), key)
        }
        return output
    }

    private suspend fun extractLocalPassWithRetry(
        bookId: String,
        generator: TextGenerator,
        title: String,
        author: String,
        chapter: BookChapter,
        identity: com.booknext.app.data.local.db.ChapterIdentityEntity,
        pass: KnowledgeLocalPass,
        knownCharacters: List<String>,
        checkpoints: KnowledgePassCheckpoint,
    ): KnowledgeChunkExtractor.Result {
        var attempt = 1
        while (true) {
            val startedAt = System.currentTimeMillis()
            var result = try {
                KnowledgeChunkExtractor.extract(
                    generator = generator,
                    title = title,
                    author = author,
                    chapters = listOf(chapter),
                    includeBlockSummary = false,
                    attempt = attempt,
                    forceEvents = true,
                    localPass = pass,
                    knownCharacters = knownCharacters,
                    checkpoints = checkpoints,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                attemptRecorder.recordUnexpectedFailure(
                    bookId = bookId,
                    chapters = listOf(chapter),
                    identities = mapOf(chapter.index to identity),
                    model = generator.label,
                    mode = KnowledgeExtractionAttemptMode.MULTI_PASS,
                    passIndex = pass.index,
                    promptVersion = KnowledgeLocalPass.PROMPT_VERSION,
                    schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
                    startedAt = startedAt,
                    failure = KnowledgeRetryPolicy.classify(error),
                )
                throw error
            }
            attemptRecorder.recordResult(
                bookId = bookId,
                chapters = listOf(chapter),
                identities = mapOf(chapter.index to identity),
                model = generator.label,
                mode = KnowledgeExtractionAttemptMode.MULTI_PASS,
                passIndex = pass.index,
                promptVersion = KnowledgeLocalPass.PROMPT_VERSION,
                schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
                startedAt = startedAt,
                result = result,
            )
            result = confirmPendingEvents(
                bookId = bookId,
                generator = generator,
                title = title,
                author = author,
                chapters = listOf(chapter),
                identities = mapOf(chapter.index to identity),
                model = generator.label,
                promptVersion = KnowledgeLocalPass.PROMPT_VERSION,
                schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
                attempt = attempt,
                result = result,
            )
            if (!result.failed) return result
            val action = KnowledgeRetryPolicy.action(
                failure = result.failureType,
                attempt = attempt,
                hasFailedChapters = true,
            )
            if (action != KnowledgeFailureAction.RETRY_SAME_BATCH) return result
            delay(KnowledgeRetryPolicy.retryDelayMs(attempt, result.failureType))
            attempt++
        }
    }

    private suspend fun refineFlaggedEvents(
        bookId: String,
        title: String,
        block: KnowledgeBlockPlan,
        generator: TextGenerator,
        identities: Map<Int, ChapterIdentityEntity>,
        attempt: Int,
        result: KnowledgeChunkExtractor.Result,
    ): KnowledgeChunkExtractor.Result {
        val draft = result.draft ?: return result
        val sourceByIndex = block.chapters.associateBy { it.index }
        val flaggedChapterIds = draft.chapters.mapNotNull { chapter ->
            val source = sourceByIndex[chapter.chapterIndex] ?: return@mapNotNull null
            if (result.chapterStates[chapter.chapterIndex]?.status == com.booknext.app.ai.KnowledgeExtractionCompletion.INVALID) return@mapNotNull null
            val density = KnowledgeEventDensityPolicy.evaluate(
                source.text.length,
                chapter.events.size,
            )
            val hasMicroActions = chapter.events.any { event ->
                com.booknext.app.ai.KnowledgeGoldenEvaluation.isLikelyMicroAction(
                    event.text,
                    event.participants,
                )
            }
            chapter.chapterIndex.takeIf { density.overdense || hasMicroActions }
        }.toSet()
        if (flaggedChapterIds.isEmpty()) return result

        val chapters = draft.chapters.toMutableList()
        val failed = result.failedChapterIds.toMutableSet()
        val chapterStates = result.chapterStates.toMutableMap()
        val eventStates = result.eventStates.toMutableMap()
        val issues = draft.issues.toMutableList()
        var removedEvents = 0
        var refinementFailure: KnowledgeCallFailure? = null

        flaggedChapterIds.forEach { chapterIndex ->
            val arrayIndex = chapters.indexOfFirst { it.chapterIndex == chapterIndex }
            val original = chapters.getOrNull(arrayIndex) ?: return@forEach
            val source = sourceByIndex[chapterIndex] ?: return@forEach
            val startedAt = System.currentTimeMillis()
            val refined = KnowledgeEventRefiner.refine(
                generator = generator,
                bookTitle = title,
                chapter = source,
                chapterSummary = original.summary,
                candidates = original.events,
                attempt = attempt,
            )
            attemptRecorder.recordEventRefinement(
                bookId = bookId,
                chapter = source,
                identity = identities[chapterIndex],
                model = generator.label,
                promptVersion = KnowledgeChunkPrompts.PROMPT_VERSION,
                schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
                startedAt = startedAt,
                refinement = refined,
            )
            if (refined.failed) {
                if (chapterIndex in failed) {
                    refinementFailure = refined.failureType
                }
                issues += "章节 $chapterIndex 事件精炼失败：${refined.errorMessage.orEmpty()}"
                return@forEach
            }
            val events = if (refined.confirmedEmpty) emptyList() else refined.events
            val refinedDensity = KnowledgeEventDensityPolicy.evaluate(
                source.text.length,
                events.size,
            )
            if (refinedDensity.overdense) {
                refinementFailure = KnowledgeCallFailure.EVENT_OVERDENSE
                failed += chapterIndex
                issues += "章节 $chapterIndex 事件精炼后仍超过密度上限 ${refinedDensity.hardMax}"
                return@forEach
            }
            chapters[arrayIndex] = original.copy(
                events = events,
                eventsConfirmedEmpty = refined.confirmedEmpty,
            )
            val completion = if (events.isNotEmpty()) {
                KnowledgeExtractionCompletion.COMPLETE
            } else {
                KnowledgeExtractionCompletion.EMPTY_CONFIRMED
            }
            chapterStates[chapterIndex] = com.booknext.app.ai.KnowledgeChapterExtractionState(
                status = completion,
                issues = listOf("事件精炼 ${original.events.size}→${events.size}"),
            )
            eventStates[chapterIndex] = completion
            failed -= chapterIndex
            removedEvents += (original.events.size - events.size).coerceAtLeast(0)
            issues += "章节 $chapterIndex 事件精炼：${original.events.size}→${events.size}"
        }

        val outputFailureType = when {
            result.formatMismatch -> KnowledgeCallFailure.FORMAT
            result.finishReason.equals("length", ignoreCase = true) ->
                KnowledgeCallFailure.OUTPUT_TRUNCATED
            else -> null
        }
        val allResolved = failed.isEmpty() && outputFailureType == null
        val failureType = if (allResolved) {
            KnowledgeCallFailure.NONE
        } else {
            refinementFailure
                ?: outputFailureType
                ?: result.failureType.takeIf { it != KnowledgeCallFailure.NONE }
                ?: KnowledgeCallFailure.EVENT_OVERDENSE
        }
        val failedChapterIds = if (failed.isEmpty() && outputFailureType != null) {
            result.failedChapterIds
        } else {
            failed
        }
        val distinctIssues = issues.distinct()
        return result.copy(
            draft = draft.copy(chapters = chapters, issues = distinctIssues),
            failed = !allResolved,
            errorMessage = distinctIssues.takeIf { it.isNotEmpty() }?.joinToString("；"),
            resultCategory = if (allResolved) {
                "success_with_refinement"
            } else {
                KnowledgeRetryPolicy.category(failureType)
            },
            failureType = failureType,
            failedChapterIds = failedChapterIds,
            droppedEvents = result.droppedEvents + removedEvents,
            chapterStates = chapterStates,
            eventStates = eventStates,
        )
    }

    private suspend fun confirmPendingEvents(
        bookId: String,
        generator: TextGenerator,
        title: String,
        author: String,
        chapters: List<BookChapter>,
        identities: Map<Int, com.booknext.app.data.local.db.ChapterIdentityEntity>,
        model: String,
        promptVersion: Int,
        schemaVersion: Int,
        attempt: Int,
        result: KnowledgeChunkExtractor.Result,
    ): KnowledgeChunkExtractor.Result {
        val pending = chapters.filter { chapter ->
            result.eventStates[chapter.index] ==
                com.booknext.app.ai.KnowledgeExtractionCompletion.PARTIAL &&
                result.chapterStates[chapter.index]?.status ==
                com.booknext.app.ai.KnowledgeExtractionCompletion.PARTIAL
        }
        var resolved = result
        pending.forEach { chapter ->
            val startedAt = System.currentTimeMillis()
            val confirmation = try {
                KnowledgeChunkExtractor.confirmEventPresence(
                    generator = generator,
                    title = title,
                    author = author,
                    chapter = chapter,
                    attempt = attempt,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                attemptRecorder.recordEventConfirmation(
                    bookId = bookId,
                    chapter = chapter,
                    identity = identities[chapter.index],
                    model = model,
                    status = KnowledgeChunkExtractor.EventPresence.UNKNOWN,
                    promptVersion = promptVersion,
                    schemaVersion = schemaVersion,
                    startedAt = startedAt,
                    finishReason = null,
                    errorCode = KnowledgeRetryPolicy.classify(error).name,
                )
                return@forEach
            }
            attemptRecorder.recordEventConfirmation(
                bookId = bookId,
                chapter = chapter,
                identity = identities[chapter.index],
                model = model,
                status = confirmation.status,
                promptVersion = promptVersion,
                schemaVersion = schemaVersion,
                startedAt = startedAt,
                finishReason = confirmation.finishReason,
                errorCode = confirmation.failureType.takeUnless {
                    it == KnowledgeCallFailure.NONE
                }?.name,
            )
            if (confirmation.status == KnowledgeChunkExtractor.EventPresence.NONE) {
                resolved = KnowledgeEventConfirmationPolicy.applyNoEvents(resolved, chapter.index)
            } else if (confirmation.status == KnowledgeChunkExtractor.EventPresence.PRESENT) {
                val fallbackStartedAt = System.currentTimeMillis()
                val fallback = try {
                    KnowledgeChunkExtractor.extractEventCandidates(
                        generator = generator,
                        title = title,
                        author = author,
                        chapter = chapter,
                        attempt = attempt,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    null
                }
                if (fallback != null) {
                    attemptRecorder.recordEventFallback(
                        bookId = bookId,
                        chapter = chapter,
                        identity = identities[chapter.index],
                        model = model,
                        fallback = fallback,
                        promptVersion = promptVersion,
                        schemaVersion = schemaVersion,
                        startedAt = fallbackStartedAt,
                    )
                    when {
                        fallback.events.isNotEmpty() ->
                            resolved = KnowledgeEventConfirmationPolicy.applyEvents(
                                resolved,
                                chapter.index,
                                fallback.events,
                            )
                        fallback.confirmedEmpty ->
                            resolved = KnowledgeEventConfirmationPolicy.applyNoEvents(
                                resolved,
                                chapter.index,
                            )
                    }
                }
            }
        }
        return resolved
    }

    /**
     * 本地小模型稳定输出旧格式时，将结果转成可计数、可检索的基础 V2 事实。
     * 这不是完整 V2，知识类型明确标为 LOCAL_FALLBACK。
     */
    suspend fun writeLocalFallback(
        bookId: String,
        model: String,
        block: KnowledgeBlockPlan,
        chapter: BookChapter,
        extraction: ExtractPrompts.ChapterExtraction,
    ): Boolean {
        val draft = KnowledgeLocalFallbackAdapter.chapterDraft(
            chapterIndex = chapter.index,
            source = chapter.text,
            extraction = extraction,
        ) ?: return false
        val identities = stateDao.identitiesFor(bookId).associateBy { it.chapterIndex }
        val written = writer.writeBlock(
            bookId = bookId,
            model = model,
            identities = identities,
            draft = com.booknext.app.ai.KnowledgeChunkDraft(
                blockSummary = null,
                chapters = listOf(draft),
            ),
            blockIndex = block.blockIndex,
            blockStart = block.startChapterIndex,
            blockEnd = block.endChapterIndex,
            blockSummary = null,
            chapterSources = mapOf(chapter.index to chapter.text),
            summaryKnowledgeType = KnowledgeType.LOCAL_FALLBACK.name,
        )
        return written.ok
    }

    /** 按需为单章补齐事件，并把该章升级为完整 V2。 */
    suspend fun enrichChapterEvents(
        bookId: String,
        title: String,
        author: String,
        chapter: BookChapter,
        generator: TextGenerator,
    ): String? {
        val identities = stateDao.identitiesFor(bookId).associateBy { it.chapterIndex }
        val startedAt = System.currentTimeMillis()
        val extracted = try {
            KnowledgeChunkExtractor.extract(
                perChapter = segmentCheckpoints(bookId, listOf(chapter), identities, generator, title, author, true),
                generator = generator,
                title = title,
                author = author,
                chapters = listOf(chapter),
                includeBlockSummary = false,
                forceEvents = true,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            attemptRecorder.recordUnexpectedFailure(
                bookId = bookId,
                chapters = listOf(chapter),
                identities = identities,
                model = generator.label,
                mode = KnowledgeExtractionAttemptMode.DIRECT,
                passIndex = 0,
                promptVersion = KnowledgeChunkPrompts.PROMPT_VERSION,
                schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
                startedAt = startedAt,
                failure = KnowledgeRetryPolicy.classify(error),
            )
            throw error
        }
        attemptRecorder.recordResult(
            bookId = bookId,
            chapters = listOf(chapter),
            identities = identities,
            model = generator.label,
            mode = KnowledgeExtractionAttemptMode.DIRECT,
            passIndex = 0,
            promptVersion = KnowledgeChunkPrompts.PROMPT_VERSION,
            schemaVersion = KnowledgeChunkPrompts.SCHEMA_VERSION,
            startedAt = startedAt,
            result = extracted,
        )
        if (extracted.failed) return extracted.errorMessage ?: "事件补齐未完成"
        val draft = extracted.draft ?: return extracted.errorMessage ?: "事件补齐失败"
        val valid = draft.chapters.firstOrNull { it.chapterIndex == chapter.index }
            ?: return extracted.errorMessage ?: "事件补齐结果缺少目标章节"
        val written = writer.writeBlock(
            bookId = bookId,
            model = generator.label,
            identities = identities,
            draft = draft.copy(chapters = listOf(valid), blockSummary = null),
            blockIndex = chapter.index / generator.knowledgeBlockChapters.coerceAtLeast(1),
            blockStart = chapter.index,
            blockEnd = chapter.index,
            blockSummary = null,
            chapterSources = mapOf(chapter.index to chapter.text),
            summaryKnowledgeType = KnowledgeType.EXPLICIT.name,
        )
        return if (written.ok) null else written.message
    }

    private fun mergeResults(block: KnowledgeBlockPlan, results: List<BlockResult>): BlockResult {
        val done = LinkedHashSet<Int>()
        val failed = LinkedHashSet<Int>()
        val errors = ArrayList<String>()
        results.forEach {
            done += it.done
            failed += it.failed
            it.error?.takeIf(String::isNotBlank)?.let(errors::add)
        }
        failed.removeAll(done)
        val unaccounted = block.chapters.map { it.index }.toSet() - done - failed
        failed += unaccounted
        if (unaccounted.isNotEmpty()) {
            errors += "批次结果漏记章节：${KnowledgeProgressFormat.formatRanges(unaccounted)}"
        }
        return BlockResult(
            done,
            failed,
            errors.distinct().joinToString("；").ifBlank { null },
            systemicFailures = results.sumOf { it.systemicFailures },
        )
    }

    private fun systemicFailureCount(failure: KnowledgeCallFailure, attempt: Int): Int = when {
        failure == KnowledgeCallFailure.AUTH -> KnowledgeRetryPolicy.MAX_CHAPTER_ATTEMPTS
        KnowledgeRetryPolicy.isSystemic(failure) -> attempt
        else -> 0
    }

    suspend fun aggregateIfComplete(
        bookId: String,
        title: String,
        author: String,
        block: KnowledgeBlockPlan,
        generator: TextGenerator,
    ): String? {
        val expected = block.chapters.map { it.index }.toSet()
        val facts = eventDao.v2SummaryFactsInRange(bookId, block.startChapterIndex, block.endChapterIndex)
            .filter { it.chapterIndex in expected }
        val existing = dependencyDao.blocksFor(bookId).firstOrNull { it.blockIndex == block.blockIndex }
        val blockId = existing?.blockId
            ?: "v2_" + ChapterIdentityPlanner.sha256("block\u0000$bookId\u0000${block.blockIndex}").take(28)
        if (!facts.map { it.chapterIndex }.toSet().containsAll(expected)) {
            if (existing?.status == KnowledgeBlockStatus.COMPLETED.name) {
                dependencyDao.upsertBlock(
                    existing.copy(
                        status = KnowledgeBlockStatus.STALE.name,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            return null
        }
        if (existing?.status == KnowledgeBlockStatus.COMPLETED.name) {
            upsertBlockDependencies(bookId, blockId, facts)
            return null
        }
        // 块摘要是逐章摘要的机械聚合，不再额外发起一次模型调用。
        // 这样速度和分析成本只取决于逐章抽取，问答时命中块也能直接返回。
        val summary = facts.sortedBy { it.chapterIndex }
            .joinToString("\n") { fact ->
                "第${fact.chapterIndex + 1}章：${fact.objectText.trim().take(260)}"
            }
            .take(4_000)
        if (summary.isBlank()) return "块摘要为空"
        val blockEntity = KnowledgeBlockEntity(
                blockId = blockId,
                bookId = bookId,
                blockIndex = block.blockIndex,
                startChapter = block.startChapterIndex,
                endChapter = block.endChapterIndex,
                summary = summary,
                kind = KnowledgeBlockKind.AGGREGATED.name,
                status = KnowledgeBlockStatus.COMPLETED.name,
                promptVersion = ChapterExtractor.PROMPT_VERSION,
                schemaVersion = ChapterExtractor.SCHEMA_VERSION,
                model = generator.label,
            )
        dependencyDao.upsertBlock(blockEntity)
        upsertBlockDependencies(bookId, blockId, facts)
        searchIndexer.replaceBlock(blockEntity)
        return null
    }

    private suspend fun upsertBlockDependencies(
        bookId: String,
        blockId: String,
        facts: List<com.booknext.app.data.local.db.KnowledgeFactEntity>,
    ) {
        dependencyDao.deleteDependenciesForChild(bookId, "BLOCK", blockId)
        val rows = facts
            .map { it.stableChapterId }
            .distinct()
            .map { stableChapterId ->
                KnowledgeDependencyEntity(
                    bookId = bookId,
                    parentType = "CHAPTER",
                    parentId = stableChapterId,
                    childType = "BLOCK",
                    childId = blockId,
                )
            }
        if (rows.isNotEmpty()) dependencyDao.insertDependencies(rows)
    }
}
