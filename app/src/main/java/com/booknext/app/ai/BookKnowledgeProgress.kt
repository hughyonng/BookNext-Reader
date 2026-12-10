package com.booknext.app.ai

/** B6：知识库后台构建跑到哪一步了。 */
enum class KnowledgeBuildPhase {
    /** 还没开工（或者已经全部完成后被清掉了进度条目） */
    IDLE,
    /** 在逐章抽取 */
    CHAPTERS,
    /** 逐章抽取完了，在生成分层摘要（常规书这一阶段不会出现，因为它压根不分层） */
    LAYERS,
    /** 本轮调度结束；若 [KnowledgeBuildProgress.failedChapters] 大于 0，表示部分章节仍需重试。 */
    DONE,
    /** 2026-12-05 A7 复核修复：连续失败次数超过上限（见 [BookKnowledgeScheduler] 的
     *  `MAX_CONSECUTIVE_FAILURES`），整个任务才会真的停在这里——单次、偶发的失败不再让整本书停摆，
     *  会记一笔（[KnowledgeBuildProgress.failedChapters]）后继续跑后面的章节，用户可以之后单独重试
     *  失败的章节（[com.booknext.app.data.repository.ChapterKnowledgeRepository.resetChapterStatus]）。 */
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
    /** L1 固定 10 章块和旧分层摘要共用的进度展示；旧代码只填 doneLayers 时保持兼容。 */
    val l1DoneBlocks: Int = 0,
    val l1TotalBlocks: Int = 0,
    val errorMessage: String? = null,
    /** 调度器当前正在处理的章节；用于持久化断点和 UI 恢复。 */
    val currentChapterIndex: Int = 0,
    /** 2026-12-05 A7 复核修复新增：这一轮里累计失败（但没有导致整体停摆）的章节数——单次失败不再
     * 整本书停摆，这个数字让用户/排障者能看到"有多少章还没整理好、可能需要手动重试" */
    val failedChapters: Int = 0,
    /** 书籍源文件本身不存在的章节；不消耗模型重试次数。 */
    val sourceMissingChapters: Int = 0,
    /** 当前建库模型和本轮使用的批次上限，用于 UI 解释“为什么完成数还没变”。 */
    val activeModel: String = "",
    val batchSize: Int = 0,
    /** 本轮实际使用的单批输入字符预算，供进度卡预览真实批次。 */
    val batchInputChars: Int = 0,
    /** 本轮使用的知识块大小；批次规划发生在该知识块内部。 */
    val blockSize: Int = 10,
    /** 2026-12-05 第二轮复核修复新增：从第0章开始连续覆盖到的最后一章下标（[KnowledgeCoverage.continuousCoverage]
     * 的结果，-1表示连第0章都没覆盖）——锚点优先排序下章节是跳着完成的，"已整理N章"这个计数不说明
     * 是哪些章节；这个字段才是回答"从头稳定可用到第几章"的数字，给进度文案和界面展示用 */
    val continuousCoverageEnd: Int = -1,
    val coverageTarget: KnowledgeCoverageTarget = KnowledgeCoverageTarget.BASIC,
    val buildMode: KnowledgeBuildMode = KnowledgeBuildMode.EFFICIENCY,
)

/**
 * B6：进度文案（计划书 17.2 原文："常规书文案'正在整理，马上完成'，超长篇'已整理到第N章'进度式"）。
 * 中篇归并到和超长篇同一档进度式文案——中篇也可能有大几十到接近 300 章，看具体数字比看一句
 * "马上完成"更有用；真正几秒就能跑完、"马上完成"这句话不会说谎的只有常规书（<=50 章）。
 *
 * 2026-12-05 A7 复核修复：原来超长篇文案是"已整理到第N章"，隐含"按顺序整理、N是当前进度边界"的意思——
 * 现在调度器改成锚点优先顺序遍历（见 [AnchorOrder]），章节是跳着完成的，不再有"整理到第N章"这种
 * 连续边界概念，文案改成"已整理 N 章（共M章）"这种纯计数表述，不再暗示顺序。
 */
object KnowledgeBuildProgressText {
    fun describe(progress: KnowledgeBuildProgress): String = when (progress.phase) {
        KnowledgeBuildPhase.IDLE -> ""
        KnowledgeBuildPhase.DONE ->
            when {
                progress.sourceMissingChapters > 0 && progress.failedChapters > 0 ->
                    "本轮完成，${progress.failedChapters} 章待重试，源文件缺 ${progress.sourceMissingChapters} 章"
                progress.sourceMissingChapters > 0 ->
                    "已整理可读取内容，源文件缺 ${progress.sourceMissingChapters} 章"
                progress.failedChapters > 0 -> "本轮完成，${progress.failedChapters} 章待重试"
                else -> "已整理完成"
            }
        KnowledgeBuildPhase.FAILED -> "整理失败：${progress.errorMessage?.ifBlank { null } ?: "未知原因"}"
        KnowledgeBuildPhase.CHAPTERS ->
            if (progress.scale == BookScale.REGULAR) "正在整理，马上完成"
            else buildString {
                append("已整理 ${progress.doneChapters} 章（共${progress.totalChapters}章）")
                if (progress.continuousCoverageEnd >= 0) append("，连续覆盖到第${progress.continuousCoverageEnd + 1}章")
                if (progress.failedChapters > 0) append("，其中 ${progress.failedChapters} 章失败待重试")
                if (progress.sourceMissingChapters > 0) append("，源文件缺 ${progress.sourceMissingChapters} 章")
            }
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

/** 知识库进度卡使用的纯格式化逻辑：覆盖区间、区间缺口和用户可读错误。 */
object KnowledgeProgressFormat {
    fun ranges(indices: Collection<Int>): List<IntRange> {
        val sorted = indices.distinct().sorted()
        if (sorted.isEmpty()) return emptyList()
        val result = ArrayList<IntRange>()
        var start = sorted.first()
        var end = start
        for (index in sorted.drop(1)) {
            if (index == end + 1) {
                end = index
            } else {
                result += start..end
                start = index
                end = index
            }
        }
        result += start..end
        return result
    }

    fun formatRanges(indices: Collection<Int>, maxRanges: Int = 6): String {
        val ranges = ranges(indices)
        if (ranges.isEmpty()) return "无"
        val shown = ranges.take(maxRanges).joinToString("、") { range ->
            if (range.first == range.last) {
                "第${range.first + 1}章"
            } else {
                "第${range.first + 1}–${range.last + 1}章"
            }
        }
        return if (ranges.size > maxRanges) "$shown，另有${ranges.size - maxRanges}段" else shown
    }

    fun gapsWithinSpan(indices: Collection<Int>): List<Int> {
        if (indices.isEmpty()) return emptyList()
        val present = indices.toSet()
        val first = present.min()
        val last = present.max()
        return (first..last).filter { it !in present }
    }

    /**
     * 把内部错误整理成面向用户的一句话。内部章节下标统一加一；同一批次重复九次的
     * “期望=[221] 实际=[]”聚合成一个连续区间，不再整段铺满卡片。
     */
    fun friendlyError(raw: String): String {
        if (raw.isBlank()) return ""
        val expected = Regex("""期望=\[([0-9,\s]*)]""")
            .findAll(raw)
            .flatMap { match ->
                match.groupValues[1].split(',')
                    .mapNotNull { it.trim().toIntOrNull() }
                    .asSequence()
            }
            .toSet()
        val evidenceByChapter = LinkedHashMap<Int, Int>()
        val other = raw.split('；')
            .filterNot { it.contains("章节集合不一致") }
            .mapNotNull { segment ->
                val text = segment.trim()
                val evidence = Regex("""^章节\s+(\d+).*\bevidence\b""", RegexOption.IGNORE_CASE)
                    .find(text)
                val chapter = evidence?.groupValues?.get(1)?.toIntOrNull()
                if (chapter != null) {
                    evidenceByChapter[chapter] = (evidenceByChapter[chapter] ?: 0) + 1
                    null
                } else {
                    humanizeChapterReferences(text).takeIf { it.isNotBlank() }
                }
            }
            .distinct()
        val evidenceText = evidenceByChapter.entries
            .sortedBy { it.key }
            .take(4)
            .joinToString("；") { (chapter, count) ->
                "第${chapter + 1}章：${count}处证据未匹配原文"
            }
            .let { summary ->
                val remaining = (evidenceByChapter.size - 4).coerceAtLeast(0)
                if (remaining > 0) "$summary；另有${remaining}章存在同类异常" else summary
            }
        val batchFailure = expected.takeIf { it.isNotEmpty() }?.let {
            "本次批次未返回可解析章节：${formatRanges(it)}"
        }
        return listOfNotNull(batchFailure)
            .plus(listOfNotNull(evidenceText.takeIf { it.isNotBlank() }))
            .plus(other)
            .joinToString("；")
            .take(400)
    }

    private fun humanizeChapterReferences(text: String): String =
        Regex("""章节\s+(\d+)""").replace(text.trim()) { match ->
            val index = match.groupValues[1].toIntOrNull()
            if (index == null) match.value else "第${index + 1}章"
        }
}

/**
 * B6：是否该自动开工，不用等用户确认（计划书 17.2 原文"离线后台低优先级；在线先确认章数/费用"）。
 * 离线用的是本机算力，不产生费用，开后台就自动跑；在线每次调用都是真实花费/额度，必须先让用户
 * 看一眼 [KnowledgeBuildEstimate.pendingChapters] 再决定要不要跑。
 */
object BookKnowledgeAutoStartPolicy {
    fun shouldAutoStart(source: AiSource, localUsesGpu: Boolean = false): Boolean =
        source == AiSource.LOCAL && !localUsesGpu
}
