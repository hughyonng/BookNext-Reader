package com.booknext.app.assistant.tool

enum class ToolValueType {
    STRING,
    INTEGER,
    NUMBER,
    BOOLEAN,
    ENUM,
    STRING_LIST,
}

data class ToolParameterSpec(
    val name: String,
    val type: ToolValueType,
    val required: Boolean = false,
    val description: String = "",
    val enumValues: List<String> = emptyList(),
)

sealed interface ToolArgsValidation {
    data class Valid(val values: Map<String, Any?>) : ToolArgsValidation
    data class Invalid(val message: String) : ToolArgsValidation
}

object ToolArgsValidator {
    private const val MAX_STRING = 200
    private const val MAX_LIST = 20

    fun validate(
        raw: Map<String, Any?>,
        specs: List<ToolParameterSpec>,
    ): ToolArgsValidation {
        val byName = specs.associateBy { it.name }
        val unknown = raw.keys - byName.keys
        if (unknown.isNotEmpty()) {
            return ToolArgsValidation.Invalid("未知参数：${unknown.sorted().joinToString()}")
        }
        val values = LinkedHashMap<String, Any?>()
        for (spec in specs) {
            val present = raw.containsKey(spec.name)
            val value = raw[spec.name]
            if (!present || value == null) {
                if (spec.required) {
                    return ToolArgsValidation.Invalid("缺少必需参数：${spec.name}")
                }
                continue
            }
            val valid = when (spec.type) {
                ToolValueType.STRING -> value is String &&
                    value.length <= MAX_STRING &&
                    value.isNotBlank()
                ToolValueType.INTEGER -> value is Number &&
                    value.toDouble() == value.toLong().toDouble()
                ToolValueType.NUMBER -> value is Number && value.toDouble().isFinite()
                ToolValueType.BOOLEAN -> value is Boolean
                ToolValueType.ENUM -> value is String && value in spec.enumValues
                ToolValueType.STRING_LIST -> value is List<*> &&
                    value.size <= MAX_LIST &&
                    value.all { it is String && it.length <= MAX_STRING }
            }
            if (!valid) {
                return ToolArgsValidation.Invalid(
                    "参数 ${spec.name} 类型或范围不正确，应为 ${spec.type.name.lowercase()}",
                )
            }
            values[spec.name] = when (spec.type) {
                ToolValueType.INTEGER -> (value as Number).toLong()
                ToolValueType.NUMBER -> (value as Number).toDouble()
                ToolValueType.STRING_LIST -> (value as List<*>).map { it as String }
                else -> value
            }
        }
        return ToolArgsValidation.Valid(values)
    }
}
