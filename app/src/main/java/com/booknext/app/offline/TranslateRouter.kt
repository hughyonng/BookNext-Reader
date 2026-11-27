package com.booknext.app.offline

/** 翻译引擎 */
enum class TrEngine(val key: String, val label: String) {
    AI("ai", "AI 助手"),
    OFFLINE("offline", "离线翻译"),
    /** 在线翻译：微软（默认）或谷歌，见 data/remote/OnlineTranslator */
    ONLINE("online", "在线翻译");

    companion object {
        /** 旧版本存的「google」也当在线翻译 */
        fun of(key: String?): TrEngine = if (key == "google") ONLINE else entries.firstOrNull { it.key == key } ?: AI
    }
}

/**
 * 翻译引擎的先后顺序和回退（纯逻辑，可单元测试）。
 * - 默认：AI 助手 → 离线翻译 → 在线翻译；
 * - 设置里开了「优先离线」：离线翻译 → AI 助手 → 在线翻译；
 * - 面板里选了「离线翻译」：离线在前，AI 兜底；选「在线翻译」就只用在线翻译（和以前选谷歌一样）；
 *   选「AI 助手」（默认值）时按上面两条走——也就是开了「优先离线」时离线仍然在前。
 * 不可用的（AI 没配置、离线模型没下载或手机不支持）直接跳过；在线翻译永远在最后兜底
 * （在线翻译里面再按设置先微软后谷歌，或反过来）。
 */
object TranslateRouter {
    fun order(chosen: TrEngine, preferOffline: Boolean, aiUsable: Boolean, offlineReady: Boolean): List<TrEngine> {
        if (chosen == TrEngine.ONLINE) return listOf(TrEngine.ONLINE)
        // 面板里的引擎默认是「AI 助手」，所以开了「优先离线」时离线要排到 AI 前面；手动选了「离线翻译」同样离线在前
        val ordered = if (preferOffline || chosen == TrEngine.OFFLINE) listOf(TrEngine.OFFLINE, TrEngine.AI) else listOf(TrEngine.AI, TrEngine.OFFLINE)
        val usable = ordered.filter { e ->
            when (e) {
                TrEngine.AI -> aiUsable
                TrEngine.OFFLINE -> offlineReady
                TrEngine.ONLINE -> true
            }
        }
        return usable + TrEngine.ONLINE
    }

    /**
     * 实际用的引擎和用户想用的不一样时，在译文下面说一句为什么（没有要说的返回 null）。
     * [why] 是前面那个引擎失败或不可用的原因；[usedLabel] 是实际用的那一家的名字
     * （在线翻译时传「微软翻译」或「谷歌翻译」，说明里就写具体是哪家）。
     */
    fun note(chosen: TrEngine, used: TrEngine, why: String?, usedLabel: String = used.label): String? {
        if (used == chosen) return null
        val reason = why ?: when (chosen) {
            TrEngine.AI -> "AI 助手未连接"
            TrEngine.OFFLINE -> "还没有下载离线翻译模型"
            TrEngine.ONLINE -> null
        }
        return listOfNotNull(reason, "已用$usedLabel").joinToString("，")
    }
}
