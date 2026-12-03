package com.booknext.app.ai

/**
 * B1 新增：按章节数判定书籍量级（总项目计划书第十七节用语）。
 * 贯穿 A0 取样、B5 分层摘要、B6 后台调度文案、B9 人物卡验证重点、B10 验收分组——
 * 这些后续批次都只按这个枚举分支，不用各自重新定义边界。
 *
 * 边界（计划书写的区间，取整数边界即可，不需要更细）：
 *   常规  ~20～50 章
 *   中篇  ~50～300 章
 *   超长篇 300～2000+ 章
 * 0 章（还没分完/空书）按常规处理，不单独起一档，避免消费方要多判一种状态。
 */
enum class BookScale {
    REGULAR,
    MEDIUM,
    EPIC,
    ;

    companion object {
        fun of(chapterCount: Int): BookScale = when {
            chapterCount <= 50 -> REGULAR
            chapterCount <= 300 -> MEDIUM
            else -> EPIC
        }
    }
}
