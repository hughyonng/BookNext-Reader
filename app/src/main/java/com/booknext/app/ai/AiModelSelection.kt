package com.booknext.app.ai

/** 页面级模型选择的持久化槽位。 */
enum class AiSurface(val key: String) {
    BOOK_SHEET("book_sheet"),
    HOME_CHAT("home_chat"),
    KNOWLEDGE("knowledge"),
    ;
}

/**
 * 一个页面实际使用的模型。
 *
 * 在线模型引用 provider + model；本机模型引用 localModelId。
 * 配置仍保存在「AI 助手」里，这里只负责选哪一个。
 */
data class AiModelSelection(
    val source: AiSource = AiSource.CLOUD,
    val providerId: String = AiProviders.SILICONFLOW.id,
    val model: String = AiProviders.SILICONFLOW.defaultModel,
    val localModelId: String = "",
) {
    val key: String
        get() = if (source == AiSource.LOCAL) {
            "local:$localModelId"
        } else {
            "cloud:$providerId:$model"
        }

    companion object {
        fun parse(value: String?, fallback: AiModelSelection): AiModelSelection {
            val text = value?.trim().orEmpty()
            if (text.isBlank()) return fallback
            if (text.startsWith("local:")) {
                return fallback.copy(
                    source = AiSource.LOCAL,
                    localModelId = text.removePrefix("local:").substringBefore("|"),
                )
            }
            if (!text.startsWith("cloud:")) return fallback
            val parts = text.removePrefix("cloud:").split(':', limit = 2)
            if (parts.isEmpty() || parts[0].isBlank()) return fallback
            return fallback.copy(
                source = AiSource.CLOUD,
                providerId = parts[0],
                model = parts.getOrNull(1).orEmpty(),
            )
        }
    }
}

data class AiModelOption(
    val selection: AiModelSelection,
    val label: String,
    val shortLabel: String = label,
    val available: Boolean = true,
    val unavailableReason: String = "",
)
