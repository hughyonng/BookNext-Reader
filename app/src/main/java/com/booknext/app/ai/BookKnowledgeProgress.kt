package com.booknext.app.ai

/** B6：知识库后台构建跑到哪一步了。 */
enum class KnowledgeBuildPhase {
    /** 还没开工（或者已经全部完成后被清掉了进度条目） */
    IDLE,
    /** 在逐章抽取 */
    CHAPTERS,
    /** 逐章抽取完了，在生成分层摘要（常规书这一阶段不会出现，因为它压根不分层） */
    LAYERS,
    /** 全部做完 */
    DONE,
    /** 某一次调用失败，整个任务停在这里（不自动重试——重试策略是 B2/B5 各自调用内部的事，
     *  调用本身失败说明那一层已经重试过还是不行，继续往下跑只会越跑越乱） */
    FAILED,
}

/**
 * B6：一本书知识库后台构建的进度快照（给 UI 展示用，所以字段都是已经算好的数字，不是原始状态）。
 * [totalChapters]/[doneChapters] 是逐章抽取阶段；[totalLayers]/[doneLayers] 是分层摘要阶段，
 * 常规书（不分层）这两个字段一直是 0。
 */
data class KnowledgeBuildProgress(
    val bookId: String,
    val scale: BookScale,
    val phase: KnowledgeBuildPhase = KnowledgeBuildPhase.IDLE,
    val totalChapters: Int = 0,
    val doneChapters: Int = 0,
    val totalLayers: Int = 0,
    val doneLayers: Int = 0,
    val errorMessage: String? = null,
)

/**
 * B6：进度文案（计划书 17.2 原文："常规书文案'正在整理，马上完成'，超长篇'已整理到第N章'进度式"）。
 * 中篇归并到和超长篇同一档进度式文案——中篇也可能有大几十到接近 300 章，看具体数字比看一句
 * "马上完成"更有用；真正几秒就能跑完、"马上完成"这句话不会说谎的只有常规书（<=50 章）。
 */
object KnowledgeBuildProgressText {
    fun describe(progress: KnowledgeBuildProgress): String = when (progress.phase) {
        KnowledgeBuildPhase.IDLE -> ""
        KnowledgeBuildPhase.DONE -> "已整理完成"
        KnowledgeBuildPhase.FAILED -> "整理失败：${progress.errorMessage?.ifBlank { null } ?: "未知原因"}"
        KnowledgeBuildPhase.CHAPTERS ->
            if (progress.scale == BookScale.REGULAR) "正在整理，马上完成"
            else "已整理到第${progress.doneChapters}章（共${progress.totalChapters}章）"
        KnowledgeBuildPhase.LAYERS ->
            if (progress.scale == BookScale.REGULAR) "正在整理，马上完成"
            else "正在生成分层摘要（${progress.doneLayers}/${progress.totalLayers}）"
    }
}

/**
 * B6：在线引擎开工前要给用户看一眼"这次要新抽取多少章"（计划书 17.2 原文"在线先确认章数/费用"），
 * 离线不需要这一步、直接开工。这里只是"总章数减去已经抽取过的章数"的纯计算，真正显示确认对话框、
 * 真正判断走哪条路径是调用方（AI 读书页）的事。
 */
object KnowledgeBuildEstimate {
    fun pendingChapters(totalChapters: Int, alreadySummarized: Int): Int =
        (totalChapters - alreadySummarized).coerceAtLeast(0)
}

/**
 * B6：是否该自动开工，不用等用户确认（计划书 17.2 原文"离线后台低优先级；在线先确认章数/费用"）。
 * 离线用的是本机算力，不产生费用，开后台就自动跑；在线每次调用都是真实花费/额度，必须先让用户
 * 看一眼 [KnowledgeBuildEstimate.pendingChapters] 再决定要不要跑。
 */
object BookKnowledgeAutoStartPolicy {
    fun shouldAutoStart(source: AiSource): Boolean = source == AiSource.LOCAL
}
