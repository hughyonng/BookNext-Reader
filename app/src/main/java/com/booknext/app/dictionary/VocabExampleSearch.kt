package com.booknext.app.dictionary

/**
 * 生词本里"这本书的其他例句"：把章节正文切句，找含有这个词的句子。
 * 纯文本处理，不接知识库/向量检索——复用现有 BM25/AiCorpus 太重，这里只是简单浏览辅助。
 */
object VocabExampleSearch {
    private val SENTENCE_END = setOf('。', '！', '？', '…', '.', '!', '?', '\n')

    /** 纯函数：把一段文字切成句子（遇到句末标点或换行就断开，去掉空句） */
    fun splitSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            sb.append(ch)
            if (ch in SENTENCE_END) {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) out.add(s)
                sb.clear()
            }
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    /**
     * 在多章正文里找含有 [word] 的句子（大小写不敏感），最多返回 [max] 条，按出现顺序。
     * [excludeSentence] 可选：排除和收藏时记录的那一句完全相同的句子，避免"例句"里只看到自己。
     */
    fun findExamples(
        chapters: List<Pair<Int, String>>,
        word: String,
        max: Int = 8,
        excludeSentence: String? = null,
    ): List<VocabExample> {
        val needle = word.trim()
        if (needle.isEmpty()) return emptyList()
        val lowerNeedle = needle.lowercase()
        val isAsciiWord = needle.all { it.code < 128 }
        val out = ArrayList<VocabExample>()
        for ((chapterIndex, text) in chapters) {
            if (out.size >= max) break
            for (sentence in splitSentences(text)) {
                if (out.size >= max) break
                val hit = if (isAsciiWord) {
                    Regex("\\b" + Regex.escape(lowerNeedle) + "\\b").containsMatchIn(sentence.lowercase())
                } else {
                    sentence.contains(needle)
                }
                if (!hit) continue
                if (excludeSentence != null && sentence.trim() == excludeSentence.trim()) continue
                out.add(VocabExample(chapterIndex, sentence))
            }
        }
        return out
    }
}

data class VocabExample(val chapterIndex: Int, val sentence: String)
