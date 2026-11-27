package com.booknext.app.offline

/**
 * 翻译 / 查词页上的「AI 引擎」（第八批，11-27 用户定）：四个按钮，选中谁就用谁，不再自动换成别的。
 * 每个按钮用的是「我的 → 设置 → AI 助手」里给这一类选好的那一个：
 * - 在线 AI：要输入 Key 的在线服务（硅基流动、DeepSeek……），可以单独选「翻译用的模型」；
 * - 混元翻译：腾讯混元 Hy-MT3，离线，更准确版 / 标准版；
 * - 离线 AI：本机模型（Gemma 4，以后还有别的）；
 * - 通用翻译：微软 / 谷歌的基础翻译（选的那家连不上时在这一类里换另一家，并在译文下面说明）。
 * 选中的那一类还没配好时，页面上直接显示它的配置引导。
 */
enum class TrEngine(val key: String, val label: String) {
    CLOUD("cloud", "在线 AI"),
    HUNYUAN("hunyuan", "混元翻译"),
    LOCAL("local", "离线 AI"),
    GENERAL("general", "通用翻译");

    /** 按钮上的字：通用翻译写明是微软 / 谷歌 */
    val chipLabel: String get() = if (this == GENERAL) "通用翻译（微软/谷歌）" else label

    /** 只会给译文（查词时没有读音、例句） */
    val translateOnly: Boolean get() = this == HUNYUAN || this == GENERAL

    companion object {
        /** 新装默认：通用翻译，不用配置就能用 */
        val DEFAULT = GENERAL

        /** 也认老版本存的值：offline = 离线翻译（混元），online / google = 在线翻译，ai = AI 助手 */
        fun of(key: String?): TrEngine = entries.firstOrNull { it.key == key } ?: when (key) {
            "offline" -> HUNYUAN
            "online", "google" -> GENERAL
            "ai" -> CLOUD
            else -> DEFAULT
        }
    }
}
