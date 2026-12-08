package com.booknext.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * B5：拿着一个已经选好引擎的 [TextGenerator]（调用方应该用 [FEATURE] 当 AiEngine.chat() 的 feature
 * 参数，这样 A1 的请求网关会记录这一批调用），把一层的若干条逐章摘要综合成一条分层摘要。
 *
 * 和 B2 的 [ChapterExtractor] 不一样：这里只打一次调用，不重试——材料已经是压缩过的摘要（通常几百到
 * 几千字），不是原文，没有"材料太大降量重试换质量"的问题；调用本身失败（网络/超时/未配置）已经由
 * A1 网关重试过一次了，这里再重试换不了结果，只会浪费一次调用（和 [ChapterExtractor] 的说法一致）。
 *
 * 持久化（分层摘要表）是调用方（B6 后台调度，按 [LayerPlan.readyRanges] 挑出能生成的层逐个调用这里）
 * 的事，这里只管"调用 + 解析"。
 */
object LayerSummarizer {
    /** 调用 AiEngine.chat() 时用这个当 feature 参数，A1 网关据此记录 */
    const val FEATURE = "layer_summarize"

    /** 综合改写用的采样温度：比 B2 结构化抽取（0.2，要求严格遵守行格式）略高——这里是写一段连贯的话，
     * 需要一点组织语言的余地；仍远低于聊天/解读的 0.7~0.8。打通参数通道后的保守默认值，具体数值要不要
     * 再调，等真机数据出来后再定，不是现在就锁死（和 [ChapterExtractor.TEMPERATURE] 同一套做法）。 */
    const val TEMPERATURE = 0.3

    data class Result(
        val summary: String,
        /** 调用本身失败（和"调用成功但材料为空直接不调用"是两回事） */
        val failed: Boolean,
        val errorMessage: String? = null,
    )

    /** [chapterSummaries] 按章节顺序排列的（展示标签, 摘要）；为空时直接报回空结果，不发请求 */
    suspend fun summarize(
        generator: TextGenerator,
        title: String,
        author: String,
        rangeLabel: String,
        chapterSummaries: List<Pair<String, String>>,
    ): Result {
        if (chapterSummaries.isEmpty()) return Result("", failed = false)
        val messages = LayerPrompts.messages(title, author, rangeLabel, chapterSummaries)
        val chapterNumbers = chapterSummaries.mapNotNull {
            Regex("""第(\d+)章""").find(it.first)?.groupValues?.get(1)?.toIntOrNull()
        }
        val trace = KnowledgeCallLogger.start(
            bookTitle = title,
            model = generator.label,
            chapterNumbers = chapterNumbers,
            attempt = 1,
            messages = messages,
            maxTokens = null,
        )
        val startedAt = System.nanoTime()
        val sb = StringBuilder()
        var failed = false
        var err: String? = null
        var category = "unknown"
        try {
            withContext(trace) {
                generator.stream(messages, temperature = TEMPERATURE).collect { c ->
                    when (c) {
                        is AiChunk.Text -> sb.append(c.text)
                        is AiChunk.Done -> {}
                        is AiChunk.Failed -> { failed = true; err = c.message }
                        is AiChunk.Stalled -> {}
                    }
                }
            }
            val summary = LayerPrompts.parse(sb.toString())
            category = when {
                failed -> "http_or_transport_error"
                summary.isBlank() -> "empty_response"
                else -> "success"
            }
            return if (failed) Result("", failed = true, errorMessage = err)
            else Result(summary, failed = false)
        } catch (cancelled: CancellationException) {
            category = "cancelled"
            err = cancelled.message
            throw cancelled
        } catch (error: Throwable) {
            category = "http_or_transport_error"
            err = error.message ?: error::class.simpleName
            throw error
        } finally {
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            KnowledgeCallLogger.finish(trace, category, elapsedMs, sb.toString(), err)
        }
    }
}
