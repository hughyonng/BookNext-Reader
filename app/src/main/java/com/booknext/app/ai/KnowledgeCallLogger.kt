package com.booknext.app.ai

import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 知识库 V2 单次模型调用的关联上下文。
 *
 * 通过 CoroutineContext 在同一请求的文本生成器和解析层之间传递；只在知识库抽取调用期间存在。
 */
class KnowledgeCallTrace(
    val callId: Long,
    val bookTitle: String,
    val model: String,
    val chapters: List<Int>,
    val attempt: Int,
    val inputChars: Int,
    val maxTokens: Int?,
    val passLabel: String?,
) : AbstractCoroutineContextElement(KnowledgeCallTrace) {
    companion object Key : CoroutineContext.Key<KnowledgeCallTrace>

    @Volatile var httpStatus: Int? = null
    @Volatile var promptTokens: Int? = null
    @Volatile var completionTokens: Int? = null
    @Volatile var finishReason: String? = null
}

/**
 * 只写 logcat 的应用层知识库调用日志。
 *
 * 过滤命令：
 * adb logcat -s BookNextKnowledgeCall:I
 */
object KnowledgeCallLogger {
    const val TAG = "BookNextKnowledgeCall"
    private val nextId = AtomicLong(0L)

    fun start(
        bookTitle: String,
        model: String,
        chapterNumbers: List<Int>,
        attempt: Int,
        messages: List<ChatMessage>,
        maxTokens: Int?,
        passLabel: String? = null,
    ): KnowledgeCallTrace = KnowledgeCallTrace(
        callId = nextId.incrementAndGet(),
        bookTitle = bookTitle,
        model = model,
        chapters = chapterNumbers,
        attempt = attempt,
        inputChars = messages.sumOf { it.content.length },
        maxTokens = maxTokens,
        passLabel = passLabel,
    )

    fun transport(
        trace: KnowledgeCallTrace,
        httpStatus: Int,
        promptTokens: Int?,
        completionTokens: Int?,
        finishReason: String?,
    ) {
        trace.httpStatus = httpStatus
        trace.promptTokens = promptTokens
        trace.completionTokens = completionTokens
        trace.finishReason = finishReason
    }

    fun finish(
        trace: KnowledgeCallTrace,
        result: String,
        durationMs: Long,
        raw: String,
        error: String? = null,
        droppedEvents: Int = 0,
        droppedEntities: Int = 0,
    ) {
        val chapterText = chaptersText(trace.chapters)
        val chapterCount = trace.chapters.size.coerceAtLeast(1)
        val failureText = if (result == "success") {
            ""
        } else {
            " head=${snippet(raw.take(200))} tail=${snippet(raw.takeLast(200))}"
        }
        Log.i(
            TAG,
            "call=${trace.callId} title=${snippet(trace.bookTitle, 80)} " +
                "model=${snippet(trace.model, 100)} chapters=$chapterText attempt=${trace.attempt} " +
                "inputChars=${trace.inputChars} maxTokens=${trace.maxTokens ?: "-"} " +
                "pass=${trace.passLabel ?: "-"} " +
                "http=${trace.httpStatus ?: "-"} promptTokens=${trace.promptTokens ?: "-"} " +
                "completionTokens=${trace.completionTokens ?: "-"} " +
                "finishReason=${trace.finishReason ?: "-"} outputChars=${raw.length} " +
                "durationMs=$durationMs durationPerChapterMs=${durationMs / chapterCount} " +
                "result=$result droppedEvents=$droppedEvents droppedEntities=$droppedEntities " +
                "error=${snippet(error.orEmpty(), 240)}$failureText",
        )
    }

    private fun chaptersText(chapters: List<Int>): String {
        if (chapters.isEmpty()) return "-"
        val ranges = KnowledgeProgressFormat.ranges(chapters.map { it - 1 }).joinToString(",") { range ->
            if (range.first == range.last) "${range.first + 1}" else "${range.first + 1}-${range.last + 1}"
        }
        return "[$ranges]"
    }

    private fun snippet(text: String, limit: Int = 200): String =
        text.replace("\r", "\\r")
            .replace("\n", "\\n")
            .replace("\t", "\\t")
            .take(limit)
}
