package com.booknext.app.ai

/**
 * 知识库建库策略。
 *
 * 模式只决定“做几次、如何拆分”，具体使用哪个模型仍由知识库模型选择器决定。
 */
enum class KnowledgeBuildMode(
    val key: String,
    val label: String,
    val description: String,
) {
    EFFICIENCY(
        key = "efficiency",
        label = "效率模式",
        description = "整批一次抽取，适合 DeepSeek 等高能力在线模型",
    ),
    SPEED(
        key = "speed",
        label = "速度模式",
        description = "逐章分步抽取再合并，适合在线小模型和本机模型",
    ),
    ;

    fun usesMultiPass(localModel: Boolean): Boolean = localModel || this == SPEED

    companion object {
        fun parse(value: String?): KnowledgeBuildMode =
            entries.firstOrNull { it.key == value } ?: EFFICIENCY
    }
}
