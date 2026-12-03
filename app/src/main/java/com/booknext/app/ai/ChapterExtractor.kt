package com.booknext.app.ai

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
 * 等 A0 真机日志和 B10 按量级分组验收的数据出来后再定，不是现在锁死。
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

    data class Result(
        val extraction: ExtractPrompts.ChapterExtraction,
        /** 是否真的发生了第二次调用（不管第二次结果如何） */
        val retried: Boolean,
        /** 最终采用的那次调用实际发出去的材料字数 */
        val materialChars: Int,
        /** 调用本身失败（和「调用成功但没抽到内容」是两回事，见类注释） */
        val failed: Boolean,
        val errorMessage: String? = null,
    )

    /** [scale]（B3 新增）：不传就按常规书的默认值（和以前完全一样）；传了就决定 [budget] 的默认值和是否允许重试，
     * 调用方仍可以显式传 [budget] 整体覆盖——两者独立，互不强制。 */
    suspend fun extract(
        generator: TextGenerator,
        title: String,
        author: String,
        chapterTitle: String,
        chapterText: String,
        scale: BookScale = BookScale.REGULAR,
        budget: Int = budgetFor(scale),
    ): Result {
        if (chapterText.isBlank()) return Result(ExtractPrompts.ChapterExtraction(), retried = false, materialChars = 0, failed = false)

        val material1 = chapterText.take(budget)
        val raw1 = runOnce(generator, title, author, chapterTitle, material1)
        val e1 = ExtractPrompts.parse(raw1.text)
        if (raw1.failed) return Result(e1, retried = false, materialChars = material1.length, failed = true, errorMessage = raw1.errorMessage)
        if (!e1.isEmpty) return Result(e1, retried = false, materialChars = material1.length, failed = false)

        val halved = budget / 2
        if (!retryAllowed(scale) || halved < MIN_RETRY_BUDGET || material1.length <= MIN_RETRY_BUDGET) {
            // 不允许重试（超长篇），或材料本来就不大减半没意义；直接报回第一次（空）的结果，
            // 让上层决定要不要之后用别的方式重排
            return Result(e1, retried = false, materialChars = material1.length, failed = false)
        }
        val material2 = chapterText.take(halved)
        val raw2 = runOnce(generator, title, author, chapterTitle, material2)
        val e2 = ExtractPrompts.parse(raw2.text)
        return if (raw2.failed) Result(e1, retried = true, materialChars = material1.length, failed = true, errorMessage = raw2.errorMessage)
        else Result(e2, retried = true, materialChars = material2.length, failed = false)
    }

    private data class Raw(val text: String, val failed: Boolean, val errorMessage: String?)

    private suspend fun runOnce(generator: TextGenerator, title: String, author: String, chapterTitle: String, material: String): Raw {
        val messages = ExtractPrompts.messages(title, author, chapterTitle, material)
        val sb = StringBuilder()
        var failed = false
        var err: String? = null
        generator.stream(messages, temperature = TEMPERATURE).collect { c ->
            when (c) {
                is AiChunk.Text -> sb.append(c.text)
                is AiChunk.Done -> {}
                is AiChunk.Failed -> { failed = true; err = c.message }
                is AiChunk.Stalled -> {}
            }
        }
        return Raw(sb.toString(), failed, err)
    }
}
