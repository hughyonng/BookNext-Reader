package com.booknext.app.assistant.tools

import com.booknext.app.ai.AiSettings
import com.booknext.app.ai.access.EgressTier
import com.booknext.app.ai.access.ToolRisk
import com.booknext.app.assistant.tool.AppToolDefinition
import com.booknext.app.assistant.tool.AppToolException
import com.booknext.app.assistant.tool.AppToolResult
import com.booknext.app.assistant.tool.ToolExecutionContext
import com.booknext.app.assistant.tool.ToolParameterSpec
import com.booknext.app.assistant.tool.ToolValueType
import com.booknext.app.assistant.tool.stringArg
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.repository.BookRepository
import com.booknext.app.data.repository.KnowledgeStatusService
import com.booknext.app.domain.bookqa.AskBookEvent
import com.booknext.app.domain.bookqa.AskBookMode
import com.booknext.app.domain.bookqa.AskBookRequest
import com.booknext.app.domain.bookqa.AskBookResult
import com.booknext.app.domain.bookqa.AskBookUseCase
import com.booknext.app.domain.bookqa.BackgroundKnowledgeUnavailableException
import com.booknext.app.domain.bookqa.BackgroundReadingScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class BookQaTools @Inject constructor(
    private val books: BookRepository,
    private val knowledgeStatus: KnowledgeStatusService,
    private val identities: KnowledgeBuildStateDao,
    private val settings: AiSettings,
    private val askBook: AskBookUseCase,
) {
    val definitions: List<AppToolDefinition> = listOf(
        AppToolDefinition(
            name = "book.ask",
            description = "优先使用这本书已保存的知识库和阅读进度；知识库不完整时允许当前模型补充，并在答案中区分“来自知识库”与“来自通用模型补充（非知识库）”。不重新解析整本书，也不伪造联网搜索。",
            parameters = listOf(
                ToolParameterSpec("bookId", ToolValueType.STRING, required = true, description = "本地书 ID"),
                ToolParameterSpec("question", ToolValueType.STRING, required = true, description = "要问这本书的问题"),
            ),
            risk = ToolRisk.READ_ONLY,
            egressTier = EgressTier.T2,
            timeoutMs = 90_000,
        ) { args, context ->
            answer(args.stringArg("bookId"), args.stringArg("question"), context)
        },
    )

    private suspend fun answer(
        bookId: String,
        question: String,
        context: ToolExecutionContext,
    ): AppToolResult {
        val book = books.getById(bookId)
            ?: throw AppToolException("BOOK_NOT_FOUND", "找不到 bookId=$bookId 对应的书")
        val status = knowledgeStatus.status(bookId)
        val guard = settings.spoilerGuardEnabled()
        val chapterIdentities = identities.identitiesFor(bookId)
        val totalChapters = status?.totalChapters?.takeIf { it > 0 }
            ?: chapterIdentities.size.coerceAtLeast(1)
        val maxVisible = BackgroundReadingScope.maxVisibleChapterIndex(
            progressJson = book.progress,
            readingPercent = book.readingPercent,
            isFinished = book.isFinished,
            totalChapters = totalChapters,
            identities = chapterIdentities,
            guardEnabled = guard,
        )
        if (guard && maxVisible < 0) {
            throw AppToolException(
                "NO_READ_PROGRESS",
                "防剧透已开启，但《${book.title}》还没有阅读进度，因此不能读取书籍内容。",
            )
        }
        val source = context.source
        val request = AskBookRequest(
            bookId = bookId,
            title = book.title,
            author = book.author,
            question = question,
            modelQuestion = question,
            searchHint = question,
            mode = AskBookMode.BACKGROUND_KNOWLEDGE,
            snapshot = null,
            source = source,
            bookPolicy = settings.bookPolicy(bookId),
            guardEnabled = guard,
            maxVisibleChapterIndex = maxVisible,
            history = emptyList(),
            generator = context.generator,
        )
        var completed: AskBookResult? = null
        var failure: String? = null
        try {
            askBook.execute(request).collect { event ->
                when (event) {
                    is AskBookEvent.Completed -> completed = event.result
                    is AskBookEvent.Failed -> failure = event.message
                    is AskBookEvent.Started,
                    is AskBookEvent.ContextReady,
                    is AskBookEvent.TextDelta,
                    -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackgroundKnowledgeUnavailableException) {
            throw AppToolException("KNOWLEDGE_NOT_READY", e.message ?: "知识库不可用")
        }
        val failed = failure
        if (failed != null) {
            val code = when {
                failed.startsWith("NO_READ_PROGRESS") -> "NO_READ_PROGRESS"
                else -> "BOOK_QA_FAILED"
            }
            throw AppToolException(code, failed.removePrefix("NO_READ_PROGRESS：").trim())
        }
        val result = completed
            ?: throw AppToolException("BOOK_QA_EMPTY", "知识库问答没有返回结果")
        return AppToolResult(
            data = mapOf(
                "bookId" to bookId,
                "title" to book.title,
                "answer" to result.answer,
                "scope" to result.scope,
                "overviewInsufficient" to result.overviewInsufficient,
                "knowledgeComplete" to result.knowledgeComplete,
                "allowModelSupplement" to result.allowModelSupplement,
                "citesAreRefs" to result.citesAreRefs,
                "citations" to result.citations.map {
                    val sourcePassage = result.excerpts.getOrNull(it.n - 1)
                    mapOf(
                        "n" to it.n,
                        "stableChapterId" to sourcePassage?.stableChapterId,
                        "chapterHash" to sourcePassage?.chapterHash,
                        "sourceId" to sourcePassage?.sourceId,
                        "start" to sourcePassage?.start,
                        "end" to sourcePassage?.let { p -> p.start + p.text.length },
                        "progression" to it.progression,
                        "chapter" to it.chapter,
                        "title" to it.title,
                        "snippet" to it.snippet,
                    )
                },
                "source" to source.name,
            ),
            message = result.answer,
            egressTier = EgressTier.T2,
        )
    }
}
