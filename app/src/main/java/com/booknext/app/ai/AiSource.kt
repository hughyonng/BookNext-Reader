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
