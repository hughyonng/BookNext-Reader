package com.booknext.app.ai

/**
 * 解读页、AI 读书页上的「AI 引擎」：在线 AI / 离线 AI（第八批，11-27 用户定）。
 * 两页各记各的；选中谁就用谁，用的是「我的 → 设置 → AI 助手」里给这一类选好的那一个：
 * 在线 AI = 填了 Key 的在线服务（硅基流动、DeepSeek……），离线 AI = 本机模型（Gemma 4，以后还有别的）。
 * 选中的那一类还没配好（没填 Key、没下载模型）时，页面上直接显示这一类的配置引导，不自动换成另一类。
 */
enum class AiSource(val key: String, val label: String) {
    CLOUD("cloud", "在线 AI"),
    LOCAL("local", "离线 AI");

    companion object {
        fun of(key: String?): AiSource = if (key == LOCAL.key) LOCAL else CLOUD
    }
}

/**
 * A3：每本书的 AI 策略（Project A 范围：只管「AI 读书」和「解读」这两处，不影响翻译 / 双语对照页——
 * 这两处的本书级设置留给下一个翻译类项目 Project B 一起做）。
 * 跟全局的「AI 引擎」选择（[AiSource]）是两层不同的东西：全局选的是「这一类引擎当前是谁」，
 * 本书策略是「这本书允不允许用这一类」——选中的引擎被这本书的策略挡住时，页面不自动换成别的，
 * 直接显示这本书为什么不能用、可以在哪里改（和现有「没配置好」的引导卡片是同一套交互习惯）。
 */
enum class BookAiPolicy(val key: String, val label: String) {
    /** 默认：不额外限制，和全局选择一致 */
    FOLLOW_GLOBAL("follow", "跟随全局"),
    /** 这本书只能用离线 AI，在线 AI 会被挡住 */
    LOCAL_ONLY("local_only", "仅本机"),
    /** 这本书完全不用 AI，问这本书 / 章节工具 / 解读都不可用 */
    OFF("off", "关闭 AI");

    /** 这个策略会不会挡住 [src] 这个来源 */
    fun blocks(src: AiSource): Boolean = when (this) {
        FOLLOW_GLOBAL -> false
        LOCAL_ONLY -> src == AiSource.CLOUD
        OFF -> true
    }

    companion object {
        fun of(key: String?): BookAiPolicy = entries.firstOrNull { it.key == key } ?: FOLLOW_GLOBAL
    }
}

/**
 * 第八批升级：设置里去掉了「用本机模型（代替在线服务）」和「优先用离线翻译」两个开关，
 * 改成在页面上选。老用户升级时按原来的开关和原来实际在用的引擎换算成新的选择（纯逻辑，可单元测试）。
 */
object EngineMigration {
    /**
     * 翻译页原来选的引擎 → 新的「AI 引擎」四个按钮之一（cloud / hunyuan / local / general）。
     * 原来的「AI 助手」在没配好 AI 时实际用的是在线翻译，所以换成「通用翻译」，升级后不会突然要用户去配置。
     */
    fun translateEngine(old: String?, useLocal: Boolean, localReady: Boolean, cloudUsable: Boolean, preferOffline: Boolean): String = when (old) {
        "offline" -> "hunyuan"
        "online", "google" -> "general"
        "cloud", "hunyuan", "local", "general" -> old
        else -> when {
            preferOffline -> "hunyuan"
            useLocal && localReady -> "local"
            !useLocal && cloudUsable -> "cloud"
            else -> "general"
        }
    }

    /** 解读、AI 读书原来跟着「用本机模型」开关走：开着就是离线 AI，关着是在线 AI */
    fun aiSource(useLocal: Boolean): String = if (useLocal) AiSource.LOCAL.key else AiSource.CLOUD.key
}
