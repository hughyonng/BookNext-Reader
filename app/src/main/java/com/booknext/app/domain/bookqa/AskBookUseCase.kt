package com.booknext.app.domain.bookqa

import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheKeys
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.CiteRef
import com.booknext.app.ai.Passage
import com.booknext.app.ai.PromptVersions
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.access.AiAccessGate
import com.booknext.app.ai.access.AiAccessRequest
import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** Shared book-question path for the reader sheet and the future App-level assistant. */
@Singleton
class AskBookUseCase @Inject constructor(
    private val materials: BookQaMaterialSource,
    private val backgroundMaterials: BackgroundBookMaterialSource,
    private val cache: AiCache,
    private val accessGate: AiAccessGate,
    private val knowledgeRead: com.booknext.app.data.repository.KnowledgeReadRepository? = null,
) {
    fun execute(request: AskBookRequest): Flow<AskBookEvent> = flow {
        if (
            request.mode == AskBookMode.BACKGROUND_KNOWLEDGE &&
            request.guardEnabled &&
            request.maxVisibleChapterIndex < 0
        ) {
            emit(AskBookEvent.Failed("NO_READ_PROGRESS：防剧透已开启，但这本书还没有阅读进度"))
            return@flow
        }
        val accessRequest = AiAccessRequest(
            source = request.source,
            bookPolicy = request.bookPolicy,
            guardEnabled = request.guardEnabled,
            maxVisibleChapterIndex = request.maxVisibleChapterIndex,
            egressTier = EgressTier.T2,
            toolRisk = ToolRisk.READ_ONLY,
            requestedChapterIndex = if (
                request.mode == AskBookMode.BACKGROUND_KNOWLEDGE &&
                request.guardEnabled
            ) {
                request.maxVisibleChapterIndex.coerceAtLeast(0)
            } else {
                request.snapshot?.pos?.chapter
            },
            bookId = request.bookId,
        )
        val access = accessGate.checkRequest(accessRequest)
        if (!access.allowed) {
            emit(AskBookEvent.Failed(access.message))
            return@flow
        }
        emit(AskBookEvent.Started(request.generator.label))
        try {
            when (request.mode) {
                AskBookMode.READER_CONTEXT -> {
                    val snapshot = request.snapshot
                    if (snapshot == null) {
                        emit(AskBookEvent.Failed("当前正文还在准备，请稍后重试"))
                        return@flow
                    }
                    val tool = request.tool
                    if (tool == null) {
                        executeAsk(request, snapshot, accessRequest)
                    } else {
                        executeTool(request, snapshot, tool, accessRequest)
                    }
                }
                AskBookMode.BACKGROUND_KNOWLEDGE -> {
                    executeBackground(request, accessRequest)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            emit(AskBookEvent.Failed(e.message ?: "读取知识库失败"))
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AskBookEvent>.executeBackground(
        request: AskBookRequest,
        accessRequest: AiAccessRequest,
    ) {
        val material = withContext(Dispatchers.Default) {
            backgroundMaterials.ask(
                bookId = request.bookId,
                title = request.title,
                author = request.author,
                question = request.modelQuestion,
                guard = request.guardEnabled,
                maxVisibleChapterIndex = request.maxVisibleChapterIndex,
                history = request.history,
                searchHint = request.searchHint,
            )
        }
        val resultAccess = accessGate.checkToolResult(accessRequest, EgressTier.T2)
        if (!resultAccess.allowed) {
            emit(AskBookEvent.Failed(resultAccess.message))
            return
        }
        emit(
            AskBookEvent.ContextReady(
                scope = material.scope,
                willGenerate = true,
            ),
        )
        val generated = collectAnswer(request, material.messages, material) ?: return
        val answer = ensureProvenance(generated, material, request.source)
        emit(AskBookEvent.Completed(askResult(request, material, answer)))
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AskBookEvent>.executeAsk(
        request: AskBookRequest,
        snapshot: AiCorpus.Snapshot,
        accessRequest: AiAccessRequest,
    ) {
        val material = withContext(Dispatchers.Default) {
            materials.ask(
                question = request.modelQuestion,
                snap = snapshot,
                title = request.title,
                author = request.author,
                guard = request.guardEnabled,
                history = request.history,
                bookKey = request.bookId,
                searchHint = request.searchHint,
            )
        }
        val resultAccess = accessGate.checkToolResult(accessRequest, EgressTier.T2)
        if (!resultAccess.allowed) {
            emit(AskBookEvent.Failed(resultAccess.message))
            return
        }
        emit(AskBookEvent.ContextReady(willGenerate = true))
        val generated = collectAnswer(request, material.messages, material)
            ?: return
        val answer = ensureProvenance(generated, material, request.source)
        emit(AskBookEvent.Completed(askResult(request, material, answer)))
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AskBookEvent>.executeTool(
        request: AskBookRequest,
        snapshot: AiCorpus.Snapshot,
        tool: ReadPrompts.Tool,
        accessRequest: AiAccessRequest,
    ) {
        val prepared = withContext(Dispatchers.Default) {
            materials.tool(
                tool = tool,
                snap = snapshot,
                title = request.title,
                author = request.author,
                guard = request.guardEnabled,
                bookKey = request.bookId,
            )
        }
        if (prepared == null) {
            emit(AskBookEvent.Failed("这一节还没有可用的文字，或还没读到内容"))
            return
        }
        val resultAccess = accessGate.checkToolResult(accessRequest, EgressTier.T2)
        if (!resultAccess.allowed) {
            emit(AskBookEvent.Failed(resultAccess.message))
            return
        }

        val cacheKey = toolCacheKey(request, snapshot, tool, prepared)
        val cached = if (request.force) null else cache.get(cacheKey)
        if (cached != null) {
            emit(
                AskBookEvent.ContextReady(
                    scope = prepared.scope,
                    people = prepared.people,
                    willGenerate = false,
                ),
            )
            emit(
                AskBookEvent.Completed(
                    toolResult(
                        request = request,
                        prepared = prepared,
                        answer = cached,
                        fromCache = true,
                    ),
                ),
            )
            return
        }

        emit(
            AskBookEvent.ContextReady(
                scope = prepared.scope,
                people = prepared.people,
                willGenerate = true,
            ),
        )
        val answer = collectAnswer(request, prepared.messages)
            ?: return
        if (answer.isNotBlank()) cache.put(cacheKey, "tool", answer)
        emit(
            AskBookEvent.Completed(
                toolResult(
                    request = request,
                    prepared = prepared,
                    answer = answer,
                    fromCache = false,
                ),
            ),
        )
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AskBookEvent>.collectAnswer(
        request: AskBookRequest,
        messages: List<com.booknext.app.ai.ChatMessage>,
        material: AskMaterial? = null,
    ): String? {
        val checkGuard = request.guardEnabled && material != null && knowledgeRead != null
        val answer = StringBuilder()
        var failure: AiChunk.Failed? = null
        if (material != null && com.booknext.app.BuildConfig.DEBUG && knowledgeRead != null) {
            val traceId = com.booknext.app.ai.KnowledgePassageChunker.sha256(request.bookId + "\u0000" + request.question).take(16)
            val sent = material.excerpts.mapIndexed { index, p ->
                val id = p.sourceId.ifBlank { com.booknext.app.ai.KnowledgePassageChunker.sha256(p.text) }
                "${index + 1}=${id.take(16)}@${p.chapter}[${p.start},${p.start + p.text.length})"
            }
            android.util.Log.d("BookNextEvidence", "request=$traceId mode=${request.mode} guard=${request.guardEnabled} " +
                "lastWhole=${material.lastWholeChapter} sent=" + sent.joinToString(" "))
        }
        request.generator.stream(messages).collect { chunk ->
            when (chunk) {
                is AiChunk.Text -> {
                    answer.append(chunk.text)
                    if (!checkGuard) emit(AskBookEvent.TextDelta(chunk.text))
                }
                is AiChunk.Failed -> failure = chunk
                is AiChunk.Stalled -> Unit
                AiChunk.Done -> Unit
            }
        }
        val failed = failure
        if (failed != null) {
            emit(AskBookEvent.Failed(failed.message))
            return null
        }
        if (checkGuard) {
            val known = knowledgeRead.knownEntities(request.bookId)
            val unread = com.booknext.app.ai.SpoilerGuard.unreadMentions(answer.toString(), known,
                material.lastWholeChapter ?: request.maxVisibleChapterIndex)
            if (unread.any { name -> material.excerpts.none { name in it.text } } ||
                answer.contains("【来自通用模型补充")) {
                emit(AskBookEvent.Failed("回答可能包含未读内容，已拦截。请缩小提问范围。"))
                return null
            }
        }
        return answer.toString()
    }

    internal companion object {
        fun askResult(
            request: AskBookRequest,
            material: AskMaterial,
            answer: String,
        ): AskBookResult {
            val supported = if (!material.allowModelSupplement) answer else {
                val labeled = answer.substringAfter("【来自知识库】", "")
                labeled.substringBefore("【来自通用模型补充").takeIf { !answer.startsWith("【来源说明】") }.orEmpty()
            }
            val cited = ReadPrompts.citations(supported, material.excerpts.size)
                .filter { n -> material.excerpts[n - 1].let { p ->
                    p.start >= 0 && p.text.isNotBlank() && p.start.toLong() + p.text.length <= p.chapterLength &&
                        material.messages.lastOrNull()?.content?.contains(ReadPrompts.excerptLine(n, p)) == true
                } }
            val citations = cited.map { citeOf(it, material.excerpts[it - 1]) }
            val clean = Regex("""[\[【]\s*\d{1,2}(?:\s*[,，、]\s*\d{1,2})*\s*[\]】]""").replace(answer) { marker ->
                val valid = ReadPrompts.citations(marker.value, material.excerpts.size).filter { it in cited }
                valid.joinToString("") { "[$it]" }
            }
            return AskBookResult(
                answer = clean,
                excerpts = material.excerpts,
                citations = citations,
                citesAreRefs = cited.isEmpty(),
                knowledgeCites = material.knowledgeCites,
                scope = material.scope,
                overviewInsufficient = material.overviewInsufficient,
                engine = request.generator.label,
                knowledgeComplete = material.knowledgeComplete,
                allowModelSupplement = material.allowModelSupplement,
            )
        }

        fun toolResult(
            request: AskBookRequest,
            prepared: ToolMaterial,
            answer: String,
            fromCache: Boolean,
        ): AskBookResult = AskBookResult(
            answer = answer,
            knowledgeCites = prepared.knowledgeCites,
            scope = prepared.scope,
            fromCache = fromCache,
            engine = request.generator.label,
        )

        fun toolCacheKey(
            request: AskBookRequest,
            snapshot: AiCorpus.Snapshot,
            tool: ReadPrompts.Tool,
            prepared: ToolMaterial,
        ): String = AiCacheKeys.of(
            "tool_" + tool.key,
            request.bookId + "|" + snapshot.pos.chapter + "|" +
                prepared.cacheKeyPart + "|" + request.guardEnabled,
            "",
            request.generator.cacheTag,
            PromptVersions.TOOL,
        )

        fun citeOf(number: Int, passage: Passage): CiteRef =
            CiteRef(
                number,
                passage.chapter,
                passage.progression,
                passage.title,
                passage.text.take(80),
            )

        fun ensureProvenance(
            answer: String,
            material: AskMaterial,
            source: AiSource,
        ): String {
            if (!material.allowModelSupplement) return answer
            val knowledge = answer.indexOf("【来自知识库】")
            val supplement = answer.indexOf("【来自通用模型补充（非知识库）】")
            if (knowledge >= 0 && supplement > knowledge && answer.take(knowledge).isBlank()) {
                return answer.take(supplement) + answer.drop(supplement).replace(
                    Regex("""[\[【]\s*\d+(?:\s*[,，、]\s*\d+)*\s*[\]】]"""), "")
            }
            val modelLabel = if (source == AiSource.CLOUD) "在线模型" else "本地模型"
            return buildString {
                append("【来源说明】当前知识库未完整覆盖本书，或本次没有检索到足够材料。")
                append("下面的回答没有同时给出“【来自知识库】”和“【来自通用模型补充（非知识库）】”")
                append("两段来源标注，可能混合了${modelLabel}知识，不能全部视为书内证据；")
                append("这里也没有进行实时网页搜索。\n\n")
                append(answer)
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BookQaModule {
    @Binds
    abstract fun bindMaterialSource(provider: AiBookMaterialProvider): BookQaMaterialSource

    @Binds
    abstract fun bindBackgroundMaterialSource(
        provider: BackgroundBookMaterialProvider,
    ): BackgroundBookMaterialSource
}
