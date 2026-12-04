package com.booknext.app.ai

/**
 * B5：把 B4 存下来的逐章摘要按书籍量级分层合并（RAPTOR 式分层摘要，计划书 17.5/17.12.1 对应
 * Hierarchical Merging 做法）。这里只负责"怎么分层、分层是否已经凑齐材料可以生成"两件纯函数的事
 * （可单元测试，不碰协程、不碰网络）——真正调用模型把一层的若干条逐章摘要综合成一条分层摘要是
 * [LayerSummarizer] 的事；真正驱动"书打开就后台顺序跑完所有层"的调度是 B6 的事。
 *
 * 分层规则（计划书 17.2 原文）：
 *   常规书（<=50 章）跳过分层——内容量本来就小，分层只会把本就不多的信息又摊薄一次；
 *   中篇（50~300 章）"视章节数决定"——章节数超过门槛才启用分层，否则维持扁平（B4 的逐章摘要直接够用）；
 *   超长篇（>300 章）每 30 章合一层。
 *
 * 中篇的门槛和各档的每层章数都是打通流程后的保守默认值（和 B3 的 budgetFor/retryAllowed 同一套做法），
 * 具体数值要不要再调，等 A0/B10 真机数据出来后再定，不是现在就锁死。
 */
object LayerPlan {
    /** 超长篇每层章数 */
    const val EPIC_LAYER_SIZE = 30

    /** 中篇一旦启用分层，每层章数（比超长篇小——中篇总章数本来就少，层不需要切那么粗） */
    const val MEDIUM_LAYER_SIZE = 20

    /** 中篇章节数超过这个门槛才启用分层；没超过就维持扁平，B4 的逐章摘要直接够用 */
    const val MEDIUM_LAYER_THRESHOLD = 150

    /** 这本书要不要分层、分层的话每层多少章；返回 null 表示不分层（常规书，或中篇没到门槛） */
    fun layerSizeFor(scale: BookScale, chapterCount: Int): Int? = when (scale) {
        BookScale.EPIC -> EPIC_LAYER_SIZE
        BookScale.MEDIUM -> if (chapterCount > MEDIUM_LAYER_THRESHOLD) MEDIUM_LAYER_SIZE else null
        BookScale.REGULAR -> null
    }

    /** 按 [size] 把 0 until [chapterCount] 切成连续区间（最后一层可能不满），区间两端都是章节序号
     * （从 0 开始，含首尾，和全 app 其他地方的"第几章"是同一套编号） */
    fun chunks(chapterCount: Int, size: Int): List<IntRange> {
        if (chapterCount <= 0 || size <= 0) return emptyList()
        return (0 until chapterCount step size).map { start -> start until minOf(start + size, chapterCount) }
    }

    /** 这本书完整的分层方案；不分层（[layerSizeFor] 返回 null）时就是空列表 */
    fun layersFor(scale: BookScale, chapterCount: Int): List<IntRange> =
        layerSizeFor(scale, chapterCount)?.let { chunks(chapterCount, it) } ?: emptyList()

    /**
     * 这一层要用到的每一章摘要都已经抽取完（B2/B4 落库了）才算"凑齐材料可以生成"；
     * 只要缺一章，这一层就先不生成——宁可慢一点，不要拿不完整的材料生成一条看起来完整但漏了内容的分层摘要。
     */
    fun readyRanges(ranges: List<IntRange>, summarizedChapters: Set<Int>): List<IntRange> =
        ranges.filter { range -> range.all { it in summarizedChapters } }
}
