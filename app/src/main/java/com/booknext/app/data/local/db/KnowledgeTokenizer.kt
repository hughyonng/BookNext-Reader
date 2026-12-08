package com.booknext.app.data.local.db

/**
 * 知识库检索使用的轻量分词器。
 *
 * 中文按连续汉字二元切分，外文按词切分；检索层和 FTS 写入口径必须完全一致。
 * 保持在 data 层，避免数据库 schema 反向依赖 AI 提示词模块。
 */
object KnowledgeTokenizer {
    private val ENGLISH_STOP = setOf(
        "the", "and", "for", "with", "that", "this", "from", "have", "has", "was", "were",
        "are", "you", "your", "his", "her", "she", "him", "they", "them", "what", "who",
        "how", "why", "when", "which", "not", "but", "its", "into", "about",
    )
    private val CHINESE_STOP = setOf(
        "什么", "怎么", "为什么", "哪里", "哪些", "是不", "不是", "一个", "这个", "那个",
        "我们", "他们", "你们", "以及", "这本", "本书", "书里", "里面",
    )

    private fun isCjk(c: Char): Boolean {
        val block = Character.UnicodeBlock.of(c)
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
    }

    fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        val source = text.lowercase()
        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                isCjk(c) -> {
                    var end = i
                    while (end < source.length && isCjk(source[end])) end++
                    val run = source.substring(i, end)
                    if (run.length == 1) {
                        out += run
                    } else {
                        for (start in 0 until run.length - 1) {
                            val gram = run.substring(start, start + 2)
                            if (gram !in CHINESE_STOP) out += gram
                        }
                    }
                    i = end
                }
                c.isLetterOrDigit() -> {
                    var end = i
                    while (
                        end < source.length &&
                        (source[end].isLetterOrDigit() || source[end] == '\'') &&
                        !isCjk(source[end])
                    ) {
                        end++
                    }
                    val word = source.substring(i, end).trim('\'')
                    if ((word.length >= 2 || word.all { it.isDigit() }) && word !in ENGLISH_STOP) {
                        out += word
                    }
                    i = end
                }
                else -> i++
            }
        }
        return out
    }
}
