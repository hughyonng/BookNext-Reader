package com.booknext.app.localai

/** Gemma 的计算方式：稳定优先走处理器，用户主动选择时才走显卡。 */
enum class LocalComputeMode(
    val key: String,
    val label: String,
    val description: String,
) {
    STABLE(
        key = "stable",
        label = "稳定（处理器）",
        description = "默认。界面更流畅，不占显卡，首次出字稍慢。",
    ),
    FAST(
        key = "fast",
        label = "高速（显卡）",
        description = "推理更快，但加载和连续计算时可能短暂卡顿；失败会自动改用处理器。",
    );

    /** Qwen 使用 llama.cpp，本身固定走处理器；只有 LiteRT-LM 的 Gemma 可以选择显卡。 */
    fun useGpu(model: LocalModel): Boolean =
        this == FAST && model.backend == LocalBackend.LITERT_LM

    companion object {
        fun of(value: String?): LocalComputeMode =
            entries.firstOrNull { it.key == value } ?: STABLE
    }
}
