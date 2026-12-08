package com.booknext.app.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * B2：拿着一个已经选好引擎的 [TextGenerator]（调用方应该用 [FEATURE] 当 AiEngine.chat() 的 feature 参数，
 * 这样 A1 的请求网关会记录这一批调用），对一章原文做「一次调用 + 失败重试一次」的提取。
 *
 * 重试规则（计划书 17.12.3 B2 原文：「整章解析失败率超阈值就降材料量重试一次」）：
 * 只有「这次调用正常收尾、但 [ExtractPrompts.parse] 什么都没认出来」才算触发重试条件（门槛故意设得很宽松——
 * 目的只是兜底模型完全没按格式回答的极端情况，不是挑内容质量的毛病，质量判断留给 B10 最终验收）；
 * 调用本身失败（网络/超时/未配置）不在这里重试——A1 网关已经对「像超时」的情况原样重试过一次了，
 * 这里再重试换不了结果，只会浪费一次调用。
 * 材料已经很短、减半没意义时就不重试，直接把第一次（哪怕是空的）结果报回去。
 *
 * B3（按量级细化材料量/重试次数）：[budgetFor]/[retryAllowed] 按 [BookScale] 给默认值——超长篇
 * （B6 要顺序跑几千次调用）缩小单次预算、不重试，换总耗时和电量；常规/中篇章节数不多，维持原预算、
 * 保留重试换质量。这仍然是打通参数通道后的保守起点（和 [TEMPERATURE] 一样），具体数值要不要再调，
 * 等 A0 真机日志和 B10 按量级分组验收的数据出来后再定，不是现在就锁死。
 *
 * 2026-12-05 长章节分块修复（A7 复核发现）：原来超预算的章节直接 `chapterText.take(budget)`，
 * 后半段文字根本不会进入这一章的抽取，哪怕之后整本书"整理完成"，长章节仍然可能信息缺失——
 * 《许茂和他的女儿们》这类大章套小节的书尤其容易踩到。现在章节原文超过预算时改走 [extractChunked]：
 * 按句末标点切成多块，每块各自走原来的单次调用（+ 各自的空结果重试），再把所有块的结果合并，
 * 不再静默丢弃任何内容。预算以内的章节完全走老路径，不受影响（[extractOnce]，和之前行为逐字一致）。
 *
 * 不碰持久化（B4 的事）、不碰后台调度「跟 AI 读书页已选引擎、离线后台低优先级跑」（B6 的事）。
 */
object ChapterExtractor {
    /** 调用 AiEngine.chat() 时用这个当 feature 参数，A1 网关据此记录（B6 接线时直接用这个常量，不要手写字符串） */
    const val FEATURE = "chapter_extract"

    /**
     * 结构化提取用的采样温度（B3 新增，比聊天/解读的 0.7~0.8 低很多）：这类任务要求严格按
     * SUMMARY:/EVENT:/... 行格式输出、不编造，业界常见做法是用更低的温度提升格式遵守率。
     * 这是打通参数通道后的保守默认值，本机 Gemma/Qwen 和在线云端都认这个值；具体数值要不要再调，
     * 等真机测试收集到"低温度下格式遵守率/内容质量"的数据后再定，不是现在就锁死。
     */
    const val TEMPERATURE = 0.2

    /** 单章材料预算（字），和其他章节工具同量级（本章要点 6000、前情提要/人物关系 7000）；
     * B3 要按 A0 真机日志重新定这个数，这里先给个落地能跑的默认值 */
    const val DEFAULT_BUDGET = 6000

    /** 超长篇单章预算比常规/中篇小（B3 新增）：超长篇 B6 要顺序跑几千次调用，缩小单次预算换更快、更省电；
     * 常规/中篇章节数不多，维持 [DEFAULT_BUDGET] 不变 */
    const val EPIC_BUDGET = 4000

    /** 按量级给单章材料预算默认值；调用方仍可用 [extract] 的 budget 参数整体覆盖 */
    fun budgetFor(scale: BookScale): Int = if (scale == BookScale.EPIC) EPIC_BUDGET else DEFAULT_BUDGET

    /** 按量级判断失败重试要不要做：超长篇几千章顺序跑，一章失败重试一次就是总耗时翻倍，代价在后台调度里
     * 太大，直接报空结果就好（B4/B9 的程序逻辑本来就容得下某几章没抽到东西）；常规/中篇章节少，重试换
     * 质量更值得 */
    fun retryAllowed(scale: BookScale): Boolean = scale != BookScale.EPIC

    /** 材料减到这个数以下，再减就没意义了，不重试 */
    const val MIN_RETRY_BUDGET = 1500

    /** 抽取提示词版本号（2026-12-05 A7 复核修复新增）：以后改了 [ExtractPrompts] 的提示词措辞就在这里
     * 自增——[com.booknext.app.data.repository.ChapterKnowledgeRepository] 按这个号判断一章的知识库
     * 状态是不是用旧提示词抽的，版本号对不上就不当成"已完成"直接跳过，会重新抽取 */
    const val PROMPT_VERSION = 1

    /** 抽取结果的行格式/字段版本号：以后改了 CHARS/SUMMARY 等行的解析规则（[ExtractPrompts.parse]）
     * 就在这里自增，道理和 [PROMPT_VERSION] 一样 */
    const val SCHEMA_VERSION = 1

    /** 章节分块用的断句字符，和 [BookCorpus] 切段落用的是同一个思路（往后找最近的句末标点断开，
     * 不从词中间切） */
    private const val SENTENCE_END = "。！？!?；;…\n"

    data class Result(
        val extraction: ExtractPrompts.ChapterExtraction,
        /** 是否真的发生了第二次调用（不管第二次结果如何） */
        val retried: Boolean,
        /** 最终采用的那次调用实际发出去的材料字数；分块时是所有块实际发出去的材料字数总和 */
        val materialChars: Int,
        /** 调用本身失败（和「调用成功但没抽到内容」是两回事，见类注释） */
        val failed: Boolean,
        val errorMessage: String? = null,
    )

    /** [scale]（B3 新增）：不传就按常规书的默认值（和以前完全一样）；传了就决定 [budget] 的默认值和是否允许重试，
     * 调用方仍可显式传 [budget] 整体覆盖——两者独立，互不强制。 */
    suspend fun extract(
        generator: TextGenerator,
        title: String,
        author: String,
        chapterTitle: String,
        chapterText: String,
        scale: BookScale = BookScale.REGULAR,
        budget: Int = budgetFor(scale),
        chapterIndex: Int? = null,
    ): Result {
        if (chapterText.isBlank()) return Result(ExtractPrompts.ChapterExtraction(), retried = false, materialChars = 0, failed = false)
        return if (chapterText.length <= budget) {
            extractOnce(generator, title, author, chapterTitle, chapterText, scale, budget, chapterIndex)
        } else {
            extractChunked(generator, title, author, chapterTitle, chapterText, scale, budget, chapterIndex)
        }
    }

    /** 原有的单次调用（+ 空结果时降材料量重试一次）逻辑；字数在预算以内的章节，或者分块后的每一块，走这条路径 */
    private suspend fun extractOnce(
        generator: TextGenerator,
        title: String,
        author: String,
        chapterTitle: String,
        chapterText: String,
        scale: BookScale,
        budget: Int,
        chapterIndex: Int?,
    ): Result {
        val material1 = chapterText.take(budget)
        val raw1 = runOnce(generator, title, author, chapterTitle, material1, attempt = 1, chapterIndex)
        val e1 = ExtractPrompts.parse(raw1.text)
        if (raw1.failed) return Result(e1, retried = false, materialChars = material1.length, failed = true, errorMessage = raw1.errorMessage)
        if (!e1.isEmpty) return Result(e1, retried = false, materialChars = material1.length, failed = false)

        val halved = budget / 2
        if (!retryAllowed(scale) || halved < MIN_RETRY_BUDGET || material1.length <= MIN_RETRY_BUDGET) {
            // 不允许重试（超长篇），或材料本来就不大减半没意义；直接报回第一次（哪怕是空的）的结果，
            // 让上层决定要不要之后用别的方式重排
            return Result(e1, retried = false, materialChars = material1.length, failed = false)
        }
        val material2 = chapterText.take(halved)
        val raw2 = runOnce(generator, title, author, chapterTitle, material2, attempt = 2, chapterIndex)
        val e2 = ExtractPrompts.parse(raw2.text)
        return if (raw2.failed) Result(e1, retried = true, materialChars = material2.length, failed = true, errorMessage = raw2.errorMessage)
        else Result(e2, retried = true, materialChars = material2.length, failed = false)
    }

    /**
     * 章节原文超过单次预算时走这条路径：先按 [splitIntoChunks] 切成若干块，每块各自走 [extractOnce]
     * （包括它自己的空结果重试），再把所有块的结果按顺序合并：
     * - 摘要按顺序拼接，不额外调一次模型做二次汇总——长章节本来就要跑好几次调用，再加一次汇总调用在
     *   超长篇场景下成本不划算；拼接后的摘要会比单块长一些，但信息不丢，可接受；
     * - 人物/物品跨块去重合并（直接复用 [CharacterMerger.mergeWithinChapter]，和同一章内多条记录去重是
     *   同一个函数，不用再写一套）；
     * - 事件/地点/势力合并后去重，保持先出现的顺序；
     * - 只要有任意一块的调用本身失败（不是"调用成功但没抽到东西"），整章就标记 failed，调度器据此不会
     *   把这一章当作完成——但已经成功的那些块的结果仍然按原样合并返回，不因为某一块失败就整章作废。
     */
    private suspend fun extractChunked(
        generator: TextGenerator,
        title: String,
        author: String,
        chapterTitle: String,
        chapterText: String,
        scale: BookScale,
        budget: Int,
        chapterIndex: Int?,
    ): Result {
        val chunks = splitIntoChunks(chapterText, budget)
        val results = chunks.map {
            extractOnce(generator, title, author, chapterTitle, it, scale, budget, chapterIndex)
        }
        val extractions = results.map { it.extraction }

        val summary = extractions.map { it.summary }.filter { it.isNotBlank() }.joinToString("；")
        val events = extractions.flatMap { it.events }.distinct()
        val places = extractions.flatMap { it.places }.distinct()
        val factions = extractions.flatMap { it.factions }.distinct()
        val items = extractions.flatMap { it.items }.distinctBy { it.name }
        val mergedChars = CharacterMerger.mergeWithinChapter(extractions.flatMap { it.characters })
        val sawCharsLine = extractions.any { it.sawCharsLine }
        // 只有每一块都"明确表示这一块没有人物，或者这一块确实抽到了人物"，整章合并后才算真的确认为空；
        // 只要有任何一块既没抽到人物、又没写"CHARS: 无"，就不能确认——宁可保守留着旧数据，标记不完整等重试
        val charsExplicitlyEmpty = mergedChars.isEmpty() &&
            extractions.all { it.charsExplicitlyEmpty || it.characters.isNotEmpty() }

        val merged = ExtractPrompts.ChapterExtraction(
            summary = summary,
            events = events,
            characters = mergedChars,
            places = places,
            factions = factions,
            items = items,
            droppedLines = extractions.sumOf { it.droppedLines },
            sawCharsLine = sawCharsLine,
            charsExplicitlyEmpty = charsExplicitlyEmpty,
        )
        val failedResult = results.firstOrNull { it.failed }
        return Result(
            extraction = merged,
            retried = results.any { it.retried },
            materialChars = results.sumOf { it.materialChars },
            failed = failedResult != null,
            errorMessage = failedResult?.errorMessage,
        )
    }

    /** 按句末标点把 [text] 切成若干块，每块不超过 [chunkSize]（最后一块可能更短）；文本里完全没有句末
     * 标点时（比如测试里的重复字符）就在 [chunkSize] 处硬切，不会卡死在死循环里。[text] 不超过
     * [chunkSize] 时原样作为唯一一块返回。 */
    internal fun splitIntoChunks(text: String, chunkSize: Int): List<String> {
        if (text.length <= chunkSize) return listOf(text)
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = (start + chunkSize).coerceAtMost(text.length)
            if (end < text.length) {
                // 往后最多再找半块，找到句末标点就在那里断开；找不到就维持硬切位置
                val limit = (end + chunkSize / 2).coerceAtMost(text.length)
                var i = end
                while (i < limit && text[i] !in SENTENCE_END) i++
                end = if (i < limit) i + 1 else end
            }
            val piece = text.substring(start, end)
            if (piece.isNotBlank()) out.add(piece)
            start = end
        }
        return out
    }

    private data class Raw(val text: String, val failed: Boolean, val errorMessage: String?)

    private suspend fun runOnce(
        generator: TextGenerator,
        title: String,
        author: String,
        chapterTitle: String,
        material: String,
        attempt: Int,
        chapterIndex: Int?,
    ): Raw {
        val messages = ExtractPrompts.messages(title, author, chapterTitle, material)
        val trace = KnowledgeCallLogger.start(
            bookTitle = title,
            model = generator.label,
            chapterNumbers = listOfNotNull(chapterIndex?.plus(1)),
            attempt = attempt,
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
            category = when {
                failed -> "http_or_transport_error"
                sb.isBlank() -> "empty_response"
                else -> "success"
            }
            return Raw(sb.toString(), failed, err)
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
