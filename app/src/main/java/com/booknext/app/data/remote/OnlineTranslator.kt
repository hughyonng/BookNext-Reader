package com.booknext.app.data.remote

import com.booknext.app.ai.AiSettings
import javax.inject.Inject
import javax.inject.Singleton

/** 在线翻译用哪一家（设置 → AI 助手 → 在线翻译里选，默认微软） */
enum class OnlineService(val key: String, val label: String) {
    /** 必应网页翻译：国内一般不用代理就能连 */
    MICROSOFT("microsoft", "微软翻译"),
    /** 谷歌翻译：2022 年起停了中国大陆的服务，要手机能访问 Google */
    GOOGLE("google", "谷歌翻译");

    companion object {
        fun of(key: String?): OnlineService = entries.firstOrNull { it.key == key } ?: MICROSOFT
    }
}

/** 在线翻译两家之间的先后和说明（纯逻辑，可单元测试） */
object OnlineOrder {
    /** 先用选中的那家，失败再用另一家 */
    fun order(preferred: OnlineService): List<OnlineService> = listOf(preferred) + OnlineService.entries.filter { it != preferred }

    /**
     * 这次实际用的不是选中的那家时，说明一句（例如「微软翻译不可用（连接超时），已用谷歌翻译」）；
     * 用的就是选中的那家返回 null。
     */
    fun note(preferred: OnlineService, used: OnlineService, why: String?): String? {
        if (used == preferred) return null
        val head = if (why.isNullOrBlank()) "${preferred.label}不可用" else "${preferred.label}不可用（$why）"
        return "$head，已用${used.label}"
    }

    /** 两家都失败时给用户看的话 */
    fun bothFailed(errors: List<Pair<OnlineService, String>>): String =
        if (errors.isEmpty()) "在线翻译失败" else "在线翻译失败：" + errors.joinToString("；") { (s, e) -> "${s.label}：$e" }
}

/** 一次在线翻译的结果：[service] 是这次实际用的那家 */
data class OnlineResult(
    val success: Boolean,
    val text: String = "",
    val service: OnlineService = OnlineService.MICROSOFT,
    val note: String? = null,
    val error: String = "",
)

/** 测速结果：成功给用时（毫秒），失败给原因 */
data class SpeedResult(val service: OnlineService, val millis: Long?, val error: String?)

/**
 * 在线翻译：按设置先用微软或谷歌，失败自动换另一家，并说明这次用的是哪家。
 * 阅读助手的翻译、查词在 AI 助手和离线翻译都用不了时走这里。
 */
@Singleton
class OnlineTranslator @Inject constructor(
    private val google: TranslatorService,
    private val microsoft: MicrosoftTranslator,
    private val settings: AiSettings,
) {
    val preferred: OnlineService get() = OnlineService.of(settings.onlineService)

    suspend fun translate(text: String, target: String): OnlineResult {
        val pref = preferred
        val errors = ArrayList<Pair<OnlineService, String>>()
        for (s in OnlineOrder.order(pref)) {
            val r = call(s, text, target)
            if (r.success && r.text.isNotEmpty()) {
                return OnlineResult(true, r.text, s, OnlineOrder.note(pref, s, errors.firstOrNull()?.second))
            }
            errors += s to r.error.ifBlank { "没有结果" }
            android.util.Log.w("BookNext", "在线翻译：${s.label}失败（${r.error}）")
        }
        return OnlineResult(false, service = pref, error = OnlineOrder.bothFailed(errors))
    }

    /** 测速：用一句短英文分别请求，记用时 */
    suspend fun speedTest(s: OnlineService): SpeedResult {
        val t0 = System.currentTimeMillis()
        val r = call(s, "Hello, how are you today?", "zh-CN")
        val ms = System.currentTimeMillis() - t0
        return if (r.success && r.text.isNotEmpty()) SpeedResult(s, ms, null) else SpeedResult(s, null, r.error.ifBlank { "没有结果" })
    }

    private suspend fun call(s: OnlineService, text: String, target: String): TranslationResult = when (s) {
        OnlineService.MICROSOFT -> microsoft.translate(text, target)
        OnlineService.GOOGLE -> google.translate(text, target)
    }
}
