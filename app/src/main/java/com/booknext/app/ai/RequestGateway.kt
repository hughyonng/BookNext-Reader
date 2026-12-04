package com.booknext.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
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
 * 3. 首字慢的信号：首块文字 10 秒内没到时发出 [AiChunk.Stalled]（不是失败，是"还在等"的提示）。
 *
 * 实现要点（自检时发现并修正过两次，都记在这里避免以后又踩同一个坑）：
 * - 坑①：首字等待不能单独再调一次 [inner.stream]——那样会把真实请求发两遍（在线重复计费、本机模型重复
 *   生成）。正确做法是对 [inner.stream] 只收集一次，用并发的计时协程在旁边倒计时，不新开第二次收集。
 * - 坑②：重试那一次失败尝试产生的信号（哪怕只是 Failed）不能直接转发给外面——现有调用点的写法是
 *   `is AiChunk.Failed -> failed = c` 然后循环结束后看 `failed` 是否非空来判定这次请求成不成功；如果把
 *   第一次（将被重试、最终会被第二次覆盖掉）的 Failed 也转发出去，`failed` 变量会一直停在"失败"，即使重试
 *   真的成功拿到了文字，界面也会显示成出错。所以每次尝试的所有 chunk 先缓冲在本地列表里，只有确定"这次尝试
 *   就是最终结果"（成功，或失败且不再重试）时才整批转发给外面；判定要重试的那次，缓冲的内容（包括可能已经
 *   发出的 Stalled 信号）整批丢弃，不留痕迹。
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

    val durationMs: Long? get() = finishedAt?.minus(startedAt)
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
 * 包一层 [inner]：记录这次请求，首字 [firstChunkTimeoutMs] 没到发 [AiChunk.Stalled]，
 * 完全没出字且像超时/断线时原样重试一次（最多重试一次，不换引擎、不换来源——10.0b 的铁律）。
 * [feature] 例如 "ask_book"/"tool_points"/"explain"/"translate"/"lookup"/"bilingual"；
 * [bookKey] 没有书时传空字符串。
 */
class GatewayGenerator(
    private val inner: TextGenerator,
    private val feature: String,
    private val bookKey: String,
    private val firstChunkTimeoutMs: Long = 10_000L,
) : TextGenerator {
    override val label: String get() = inner.label
    override val cacheTag: String get() = inner.cacheTag

    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = channelFlow {
        var retried = false
        while (true) {
            val record = RequestLog.start(feature, bookKey, inner.label, inner.cacheTag)
            var gotText = false
            var terminal: AiChunk? = null
            val firstArrived = AtomicBoolean(false)
            val didStall = AtomicBoolean(false)
            val buffered = mutableListOf<AiChunk>()
            val stallJob = launch {
                delay(firstChunkTimeoutMs)
                if (firstArrived.compareAndSet(false, true)) didStall.set(true)
            }
            try {
                inner.stream(messages, maxTokens, temperature).collect { c ->
                    firstArrived.set(true)
                    when (c) {
                        is AiChunk.Text -> gotText = true
                        is AiChunk.Done -> terminal = c
                        is AiChunk.Failed -> terminal = c
                        is AiChunk.Stalled -> {} // inner 不会自己发这个，这里只是让 when 穷尽
                    }
                    buffered.add(c)
                }
            } catch (e: CancellationException) {
                stallJob.cancel()
                RequestLog.finish(record, "cancelled", gotText = gotText)
                throw e
            } catch (e: Throwable) {
                // \u672c\u8f6e\u81ea\u68c0\u6392\u67e5\u65f6\u53d1\u73b0\u7684\u7f3a\u53e3\uff1a\u539f\u6765\u53ea\u6355\u83b7 CancellationException\uff0c\u5e95\u5c42\u751f\u6210\u5668\u82e5\u629b\u51fa\u6ca1\u5305\u6210
                // AiChunk.Failed \u7684\u539f\u59cb\u5f02\u5e38\uff08\u6bd4\u5982 IOException \u76f4\u51fa\uff09\u4f1a\u4ece\u8fd9\u91cc\u76f4\u63a5\u98de\u51fa\u53bb\uff0c\u8bb0\u5f55\u6c38\u8fdc\u505c\u5728\u8fdb\u884c\u4e2d\uff0c\u6392\u969c\u9762\u677f\u6570\u636e\u88ab\u6c61\u67d3\u3002\u4fdd\u8bc1\u6bcf\u4e00\u6761\u8bb0\u5f55\u65e0\u8bba\u600e\u6837\u90fd\u4f1a\u7ed3\u675f\u3002
                stallJob.cancel()
                RequestLog.finish(record, "failed", e.message, gotText = gotText)
                throw e
            }
            stallJob.cancel()
            val t = terminal
            if (t is AiChunk.Failed && !gotText && !retried && looksLikeTimeout(t.message)) {
                // 这次尝试整批丢弃（包括可能已经触发的 Stalled），外面什么都看不到，原样再来一次
                RequestLog.finish(record, "retried_timeout", t.message, gotText = false)
                retried = true
                continue
            }
            // 这次就是最终结果（成功，或失败且不再重试）：Stalled（如果真的触发过）先发，再按顺序发缓冲的内容
            if (didStall.get()) send(AiChunk.Stalled(firstChunkTimeoutMs))
            for (c in buffered) send(c)
            if (t is AiChunk.Failed) RequestLog.finish(record, "failed", t.message, gotText = gotText)
            else RequestLog.finish(record, "done", gotText = gotText)
            break
        }
    }
}
