package com.booknext.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A1：统一请求网关（第 4 轮第一段）。所有在线 AI、本机 AI 的生成都通过 [GatewayGenerator] 包一层；
 * 混元翻译形状不同（不是 [TextGenerator]），在 [com.booknext.app.offline.OfflineTranslator] 里单独调用
 * [RequestLog.start]/[RequestLog.finish] 记录，格式和这里一致。
 *
 * 只做三件事（10.0b 之后已经不再有「按任务自动排先后」「失败退回本机」那一套，这里不重新引入）：
 * 1. 记录：功能、书、来源、模型、耗时、是否被裁剪、结束原因——只存内存环形缓冲，不落库、不是用量账本（那是 A4/A5，已移入待定区）；
 * 2. 超时自动重试一次：仅当完全没有收到任何文字、且确认是网络/超时类错误时，同一来源同一模型原样再请求一次，不换引擎；
 * 3. 首字慢的信号：首块文字 [firstChunkTimeoutMs] 还没到时发出 [AiChunk.Stalled]（不是失败，是"还在等"的提示）。
 *
 * 2026-12-05 流式修复（A7 复核发现）：之前这里把每次尝试的所有 chunk（包括正文）全部缓冲在本地列表里，
 * 直到这次尝试确定是最终结果才整批 `send` 出去——这样界面收不到任何实时增量，所有经过网关的生成
 * （问这本书、章节工具、人物总结、带 feature 的在线翻译）都会退化成"一直空白，最后整段冒出来"。
 * 现在改成：
 * - [AiChunk.Text] 一到达就立即转发，不缓冲；
 * - 首块文字到达后（[RequestLog.markFirstText] 记录真实首字耗时），这次尝试立刻进入"不可整批重试"状态——
 *   之后哪怕再出一次 [AiChunk.Failed]，也只会被转发成"部分回答 + 失败"，不会悄悄重来覆盖已经显示的内容；
 * - [AiChunk.Stalled] 在计时器触发的那一刻就实时发出去，不再等到最后——即使这次尝试之后被判定要重试，
 *   用户也已经看到过"还在等"的提示，这是有意为之的行为变化，不算错误信息。
 *
 * 实现要点（自检时发现并修正过两次，都记在这里避免以后又踩同一个坑）：
 * - 坑①：首字等待不能单独再调一次 [inner.stream]——那样会把真实请求发两遍（在线重复计费、本机模型重复
 *   生成）。正确做法是对 [inner.stream] 只收集一次，用并发的计时协程在旁边倒计时，不新开第二次收集。
 * - 坑②：重试判断（"这次是不是完全没出字就超时失败"）只能在收到 [AiChunk.Failed] 的那一刻判断——判断
 *   成立就不转发这次失败、直接进入下一轮重试；判断不成立（已经出过字，或已经重试过一次，或不是超时类
 *   错误）就照常转发出去。不再有"整批缓冲、最后再决定转不转发"的中间状态。
 *
 * [AiChunk.Stalled] 是新增的变体：现有三处 `when (c) { is Text ->; is Failed ->; Done -> }`
 * （AiBookSheet/AssistantSheet/BilingualReader 共 6 处）。**自检时的一个错误假设**：最初以为语句形式的
 * sealed when 不要求穷尽，所以老代码不用改——这是记忆错误，实际编译器在 CI 上直接报错「'when' expression
 * must be exhaustive」。正确做法（已照做）：6 处都显式加了 `is AiChunk.Stalled -> {}`（或 `Unit`），行为
 * 是安静忽略，不影响原有逻辑；以后要不要显示"还在生成"提示是另一件事，不在这一步做。
 */
object RequestGateway

/** 一次请求的记录（A1 第 1 项），只在内存里，重启就没了 */
data class RequestRecord(
    val id: Long,
    val feature: String,
    val bookKey: String,
    val label: String,
    val cacheTag: String,
    val startedAt: Long,
) {
    var finishedAt: Long? = null
    var outcome: String? = null // "done" / "failed" / "cancelled" / "retried_timeout"
    var errorMessage: String? = null
    var gotText: Boolean = false
    /** 流式修复新增：第一块正文真正到达的时间戳——之前只有总耗时，排障时看不出"首字慢还是全程慢" */
    var firstTextAt: Long? = null

    val durationMs: Long? get() = finishedAt?.minus(startedAt)
    val firstTextMs: Long? get() = firstTextAt?.minus(startedAt)
}

/** 最近请求记录的环形缓冲；设置页/排障面板以后可以读 [recent] 查看 */
object RequestLog {
    private const val CAPACITY = 200
    private val lock = Any()
    private val buf = ArrayDeque<RequestRecord>(CAPACITY)
    private var nextId = 0L

    fun start(feature: String, bookKey: String, label: String, cacheTag: String): RequestRecord = synchronized(lock) {
        val r = RequestRecord(id = ++nextId, feature = feature, bookKey = bookKey, label = label, cacheTag = cacheTag, startedAt = System.currentTimeMillis())
        buf.addLast(r)
        if (buf.size > CAPACITY) buf.removeFirst()
        r
    }

    fun finish(r: RequestRecord, outcome: String, errorMessage: String? = null, gotText: Boolean = r.gotText) = synchronized(lock) {
        r.finishedAt = System.currentTimeMillis()
        r.outcome = outcome
        r.errorMessage = errorMessage
        r.gotText = gotText
    }

    /** 流式修复新增：记一下第一块正文到达的时间，只记一次（重复调用不覆盖） */
    fun markFirstText(r: RequestRecord) = synchronized(lock) {
        if (r.firstTextAt == null) r.firstTextAt = System.currentTimeMillis()
    }

    /** 最近的记录，新的在后面 */
    fun recent(limit: Int = CAPACITY): List<RequestRecord> = synchronized(lock) { buf.takeLast(limit) }

    fun clear() = synchronized(lock) { buf.clear() }
}

/** 常见几类请求的提示词版本（A6：缓存键加版本，以后改提示词措辞就在这里自增，旧缓存自动不命中） */
object PromptVersions {
    const val LOOKUP = 1
    const val TRANSLATE = 1
    const val EXPLAIN = 1
    const val TOOL = 1
    const val BILINGUAL = 1
}

/** 判断是不是"完全没出字就超时/断线"类的错误——只有这种才值得原样重试一次，不是随便什么失败都重试 */
internal fun looksLikeTimeout(message: String): Boolean {
    val m = message.lowercase()
    return m.contains("超时") || m.contains("timeout") || m.contains("连接中途断开") || m.contains("地址打不开")
}

/**
 * 包一层 [inner]：记录这次请求，首块 [firstChunkTimeoutMs] 没到发 [AiChunk.Stalled]，
 * 完全没出字且像超时/断线时原样重试一次（最多重试一次，不换引擎、不换来源——10.0b 的铁律）。
 * [feature] 例如 "ask_book"/"tool_points"/"explain"/"translate"/"lookup"/"bilingual"；
 * [bookKey] 没有书时传空字符串。
 *
 * 流式转发规则（2026-12-05 重写）：[AiChunk.Text] 到达即转发；一旦转发过文字，这次尝试就不再具备
 * "整批重试"的资格——后续哪怕失败，也只会转发成"部分回答 + 失败"，不会悄悄丢弃已显示内容再重来。
 * [AiChunk.Stalled] 由本地计时协程在超时那一刻直接发送，不依赖 [inner] 吐出任何信号。
 */
class GatewayGenerator(
    private val inner: TextGenerator,
    private val feature: String,
    private val bookKey: String,
    private val firstChunkTimeoutMs: Long = 10_000L,
) : TextGenerator, ToolCallingGenerator {
    override val label: String get() = inner.label
    override val cacheTag: String get() = inner.cacheTag
    override val isLocal: Boolean get() = inner.isLocal
    override val inputCharLimit: Int get() = inner.inputCharLimit
    override val outputTokenLimit: Int get() = inner.outputTokenLimit
    override val knowledgeBlockChapters: Int get() = inner.knowledgeBlockChapters
    override val knowledgeBatchSize: Int get() = inner.knowledgeBatchSize
    override val knowledgeConcurrency: Int get() = inner.knowledgeConcurrency
    override val knowledgeOutputTokensPerChapter: Int get() = inner.knowledgeOutputTokensPerChapter

    private val toolInner: ToolCallingGenerator?
        get() = (inner as? ToolCallingGenerator)?.takeIf { it.supportsToolCalling }

    override val supportsToolCalling: Boolean get() = toolInner != null
    override val toolTargetKey: String? get() = toolInner?.toolTargetKey

    override suspend fun complete(
        messages: List<ChatMessage>,
        maxTokens: Int?,
        temperature: Double?,
    ): Result<String>? = inner.complete(messages, maxTokens, temperature)

    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = channelFlow {
        var retried = false
        while (true) {
            val record = RequestLog.start(feature, bookKey, inner.label, inner.cacheTag)
            var gotText = false
            var shouldRetry = false
            val firstArrived = AtomicBoolean(false)
            // 首字慢的倒计时协程：和下面的 collect 并发运行，超时那一刻直接把 Stalled 发给外面，
            // 不等这次尝试结束——这是和旧版本最大的行为差异，旧版本是攒到最后才批量转发。
            val stallJob = launch {
                delay(firstChunkTimeoutMs)
                if (firstArrived.compareAndSet(false, true)) send(AiChunk.Stalled(firstChunkTimeoutMs))
            }
            try {
                inner.stream(messages, maxTokens, temperature).collect { c ->
                    firstArrived.set(true)
                    when (c) {
                        is AiChunk.Text -> {
                            // 文字一到就转发；第一次见到文字时顺手记一下真实首字耗时，
                            // 并且从这一刻起这次尝试彻底失去"整批重试"的资格。
                            if (!gotText) {
                                gotText = true
                                RequestLog.markFirstText(record)
                            }
                            send(c)
                        }
                        is AiChunk.Done -> {
                            send(c)
                            RequestLog.finish(record, "done", gotText = gotText)
                        }
                        is AiChunk.Failed -> {
                            if (!gotText && !retried && looksLikeTimeout(c.message)) {
                                // 完全没出字就超时失败，且还没重试过：这次失败不转发给外面，直接进入下一轮重试
                                RequestLog.finish(record, "retried_timeout", c.message, gotText = false)
                                shouldRetry = true
                            } else {
                                // 已经出过字，或已经重试过一次，或不是超时类错误：照常转发，不再悄悄重来
                                send(c)
                                RequestLog.finish(record, "failed", c.message, gotText = gotText)
                            }
                        }
                        is AiChunk.Stalled -> {} // inner 不会自己发这个，这里只是让 when 穷尽
                    }
                }
            } catch (e: CancellationException) {
                stallJob.cancel()
                RequestLog.finish(record, "cancelled", gotText = gotText)
                throw e
            } catch (e: Throwable) {
                // 原来只捕获 CancellationException，底层生成器若抛出没包成 AiChunk.Failed 的原始异常
                // （比如网络异常直出）会从这里直接飞出去，记录永远停在"进行中"，排障面板数据被污染。
                // 保证每一条记录无论怎样都会结束。
                stallJob.cancel()
                RequestLog.finish(record, "failed", e.message, gotText = gotText)
                throw e
            }
            stallJob.cancel()
            if (shouldRetry) {
                retried = true
                continue
            }
            break
        }
    }

    override fun streamWithTools(
        messages: List<ChatMessage>,
        tools: List<AiToolSpec>,
        maxTokens: Int?,
        temperature: Double?,
    ): Flow<AiToolStreamChunk> {
        val delegate = toolInner
            ?: return flowOf(
                AiToolStreamChunk.Failed(
                    "当前模型或请求包装层不支持原生工具调用",
                    unsupported = true,
                ),
            )
        return channelFlow {
            val record = RequestLog.start(feature, bookKey, inner.label, inner.cacheTag)
            var gotText = false
            try {
                delegate.streamWithTools(messages, tools, maxTokens, temperature).collect { chunk ->
                    when (chunk) {
                        is AiToolStreamChunk.Text -> {
                            if (!gotText) {
                                gotText = true
                                RequestLog.markFirstText(record)
                            }
                            send(chunk)
                        }
                        is AiToolStreamChunk.Completed -> {
                            RequestLog.finish(record, "done", gotText = gotText)
                            send(chunk)
                        }
                        is AiToolStreamChunk.Failed -> {
                            RequestLog.finish(record, "failed", chunk.message, gotText)
                            send(chunk)
                        }
                        is AiToolStreamChunk.Delta -> send(chunk)
                    }
                }
            } catch (e: CancellationException) {
                RequestLog.finish(record, "cancelled", gotText = gotText)
                throw e
            } catch (e: Throwable) {
                RequestLog.finish(record, "failed", e.message, gotText)
                throw e
            }
        }
    }
}
