package com.booknext.app.localai

/**
 * Qwen3.5（llama.cpp）的上下文大小：默认标准 4096，可在设置里主动切换到大上下文 8192。
 * 和 [LocalComputeMode]（Gemma 的处理器/显卡）是同一种"外面一个开关、内部按选择重新加载"的做法，
 * 但管的是不同的事——这个只影响走 llama.cpp 的 Qwen3.5-4B / Qwen3.5-9B；Gemma（LiteRT-LM）固定用
 * [LocalModel.contextTokens]（8192），不受这个设置影响。
 *
 * A0 第②步摸底新增：4096 是 11-29 接入时的保守起始值，没有真机测过是否够用；A0 三本样本书测试本身就是在
 * 4096 下跑的，已经是现成的基线数据，这里只需要测 8192 并和那份基线对比，不用重新测 4096。
 */
enum class QwenContextMode(
    val key: String,
    val label: String,
    val tokens: Int,
    val description: String,
) {
    STANDARD(
        key = "standard",
        label = "标准（4096）",
        tokens = 4096,
        description = "默认。加载更快、占用内存更少。",
    ),
    LARGE(
        key = "large",
        label = "大上下文（8192）",
        tokens = 8192,
        description = "一次能塞入更多检索材料，适合长篇书的「问这本书」；加载和生成更慢、占用内存更多，手机内存紧张或发热明显时改回标准。",
    );

    companion object {
        fun of(value: String?): QwenContextMode =
            entries.firstOrNull { it.key == value } ?: STANDARD
    }
}
