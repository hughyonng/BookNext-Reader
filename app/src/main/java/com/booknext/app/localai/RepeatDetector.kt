package com.booknext.app.localai

/**
 * A0：轻量复读检测——只扫描一次生成完成后的结果、只写日志，不改变生成逻辑、不触发重试。
 * 目的是真机测试阶段收集「复读现象出现的频率」这项数据，供以后 B3 正式做「检测到复读就停下重来」
 * 定具体阈值参考；这一步本身不实现重试。
 *
 * 两种复读形态分开检测：
 * - 同一个字符连续重复（最常见的是标点，比如"。。。。。。"或"！！！！！！"）
 * - 同一小段文字（2～8 个字符）连续原样重复出现（比如"说的话说的话说的话"）
 */
object RepeatDetector {
    /** 连续同一字符达到这个次数就算命中 */
    const val SAME_CHAR_THRESHOLD = 6

    /** 连续同一小段文字达到这个次数就算命中 */
    const val PHRASE_REPEAT_THRESHOLD = 4

    /** 小段文字检测的长度范围（字符数） */
    private val PHRASE_LENGTHS = 2..8

    data class Hit(val kind: String, val snippet: String, val repeats: Int, val position: Int)

    /** 扫一遍文字，返回命中的疑似复读片段，按出现位置排列；没有复读就是空列表 */
    fun scan(text: String): List<Hit> {
        if (text.isBlank()) return emptyList()
        return (scanSameChar(text) + scanPhrase(text)).sortedBy { it.position }
    }

    /** 给日志用的一句话摘要；没有命中返回 null（调用方可以直接 `?.let { Log.w(...) }`） */
    fun summarize(text: String): String? {
        val hits = scan(text)
        if (hits.isEmpty()) return null
        return hits.joinToString("; ") { "${it.kind}『${it.snippet}』×${it.repeats}（位置${it.position}）" }
    }

    private fun scanSameChar(text: String): List<Hit> {
        val hits = mutableListOf<Hit>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            var j = i + 1
            while (j < text.length && text[j] == c) j++
            val run = j - i
            if (run >= SAME_CHAR_THRESHOLD) hits.add(Hit("same_char", c.toString(), run, i))
            i = j
        }
        return hits
    }

    /** 固定长度的滑动窗口：窗口内容如果和紧接着后面的若干个窗口完全一样，连续出现够多次就算命中 */
    private fun scanPhrase(text: String): List<Hit> {
        val hits = mutableListOf<Hit>()
        for (len in PHRASE_LENGTHS) {
            var i = 0
            while (i + len * PHRASE_REPEAT_THRESHOLD <= text.length) {
                val unit = text.substring(i, i + len)
                // 单字符重复已经由 scanSameChar 管，这里跳过避免重复报告同一处
                if (unit.isBlank() || unit.toSet().size == 1) { i++; continue }
                var repeats = 1
                var j = i + len
                while (j + len <= text.length && text.substring(j, j + len) == unit) { repeats++; j += len }
                if (repeats >= PHRASE_REPEAT_THRESHOLD) {
                    hits.add(Hit("phrase", unit, repeats, i))
                    i = j
                } else {
                    i++
                }
            }
        }
        return hits
    }
}
