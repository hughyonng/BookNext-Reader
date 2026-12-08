package com.booknext.app.ai

/** 用户对在线模型“思考模式”的选择。 */
enum class AiThinkingMode(val key: String, val label: String) {
    ENABLED("enabled", "开启思考"),
    DISABLED("disabled", "关闭思考"),
    ;

    companion object {
        fun of(value: String?): AiThinkingMode =
            entries.firstOrNull { it.key == value } ?: ENABLED
    }
}

/** 用户填写的思考请求参数；允许完整 JSON，也允许省略最外层花括号。 */
object AiThinkingBody {
    private val protectedKeys = setOf("model", "messages", "stream")

    fun parse(raw: String): Map<String, Any?> {
        val text = raw.trim()
        if (text.isEmpty()) return emptyMap()
        val objectText = if (text.startsWith("{")) text else "{$text}"
        val parsed = MiniJson.parseOrNull(objectText) as? Map<*, *>
            ?: throw AiException("思考请求参数不是有效的 JSON 对象")
        return parsed.entries
            .mapNotNull { (key, value) -> key?.toString()?.let { it to value } }
            .filterNot { (key, _) -> key in protectedKeys }
            .toMap()
    }
}
