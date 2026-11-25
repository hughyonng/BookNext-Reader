package com.booknext.app.ai

/**
 * 极简 JSON 读写（纯 Kotlin）：AI 接口的请求和流式返回都用它。
 * 不用 org.json 的原因：单元测试里 android.jar 的 org.json 是空壳，测不了解析逻辑。
 * 解析结果：对象 → Map<String, Any?>，数组 → List<Any?>，数字 → Double / Long，其余原样。
 */
object MiniJson {

    class ParseException(msg: String) : Exception(msg)

    fun parse(s: String): Any? {
        val p = Parser(s)
        p.skipWs()
        val v = p.value()
        p.skipWs()
        if (!p.end()) throw ParseException("多余的内容，位置 ${p.i}")
        return v
    }

    /** 解析失败返回 null（流式返回里偶尔有不完整的行） */
    fun parseOrNull(s: String): Any? = try { parse(s) } catch (_: Exception) { null }

    fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** Map / List / String / Number / Boolean / null → JSON 文本 */
    fun write(v: Any?): String = when (v) {
        null -> "null"
        is String -> quote(v)
        is Boolean -> v.toString()
        is Int, is Long -> v.toString()
        is Double -> if (v.isFinite()) (if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()) else "null"
        is Float -> write(v.toDouble())
        is Number -> v.toString()
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { (k, x) -> quote(k.toString()) + ":" + write(x) }
        is Iterable<*> -> v.joinToString(",", "[", "]") { write(it) }
        is Array<*> -> v.joinToString(",", "[", "]") { write(it) }
        else -> quote(v.toString())
    }

    // ── 取值小工具 ──
    @Suppress("UNCHECKED_CAST")
    fun obj(v: Any?): Map<String, Any?>? = v as? Map<String, Any?>
    fun arr(v: Any?): List<Any?>? = v as? List<Any?>
    fun str(v: Any?): String? = v as? String

    /** 按路径取值，例如 path(json, "choices", 0, "delta", "content") */
    fun path(root: Any?, vararg keys: Any): Any? {
        var cur = root
        for (k in keys) {
            cur = when (k) {
                is Int -> arr(cur)?.getOrNull(k)
                else -> obj(cur)?.get(k.toString())
            } ?: return null
        }
        return cur
    }

    private class Parser(val s: String) {
        var i = 0
        fun end() = i >= s.length
        fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            skipWs()
            if (end()) throw ParseException("内容不完整")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> string()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) number() else throw ParseException("意外的字符 '$c'，位置 $i")
            }
        }
        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw ParseException("意外的内容，位置 $i")
            i += word.length
            return v
        }
        fun obj(): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                skipWs()
                if (end() || s[i] != '"') throw ParseException("对象的键应为字符串，位置 $i")
                val k = string()
                skipWs()
                if (end() || s[i] != ':') throw ParseException("缺少冒号，位置 $i")
                i++
                m[k] = value()
                skipWs()
                if (end()) throw ParseException("对象不完整")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return m }
                    else -> throw ParseException("对象里意外的字符，位置 $i")
                }
            }
        }
        fun arr(): List<Any?> {
            val l = ArrayList<Any?>()
            i++
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                l.add(value())
                skipWs()
                if (end()) throw ParseException("数组不完整")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return l }
                    else -> throw ParseException("数组里意外的字符，位置 $i")
                }
            }
        }
        fun string(): String {
            val sb = StringBuilder()
            i++
            while (true) {
                if (end()) throw ParseException("字符串不完整")
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (end()) throw ParseException("字符串不完整")
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseException("\\u 转义不完整")
                                sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                            }
                            else -> throw ParseException("未知转义 \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }
        fun number(): Any {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(st, i)
            return if (t.any { it == '.' || it == 'e' || it == 'E' }) t.toDouble() else (t.toLongOrNull() ?: t.toDouble())
        }
    }
}
