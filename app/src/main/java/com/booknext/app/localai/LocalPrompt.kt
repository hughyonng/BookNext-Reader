package com.booknext.app.localai

import com.booknext.app.ai.ChatMessage
import com.booknext.app.offline.ModelSizes

/**
 * 本机 AI 的纯逻辑（不碰 LiteRT-LM，方便单元测试）：
 * - 把 App 里统一的 [ChatMessage] 列表拆成「系统提示 + 之前的对话 + 最后一问」交给 LiteRT-LM 的对话；
 * - 内容太长时裁掉一部分，保证放得进模型的上下文；
 * - 显卡失败时要不要改用处理器重来；
 * - 把各种错误转成给用户看的中文。
 */
object LocalPrompt {
    /** 回答默认最多多少词元（解读、章节工具一般几百到一千多字） */
    const val DEFAULT_MAX_OUTPUT = 1536

    /** 给模板、角色标记等留的余量 */
    private const val MARGIN = 256

    /** 之前的一条对话：[fromUser] = 用户说的；否则是模型说的 */
    data class Turn(val fromUser: Boolean, val text: String)

    data class Parts(val system: String?, val history: List<Turn>, val last: String)

    /** 拆分：所有 system 合在一起；最后一条当作这次的提问；中间的按顺序作为之前的对话 */
    fun split(messages: List<ChatMessage>): Parts {
        val sys = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content.trim() }.trim()
        val rest = messages.filter { it.role != "system" && it.content.isNotBlank() }
        if (rest.isEmpty()) return Parts(sys.ifBlank { null }, emptyList(), "")
        val history = rest.dropLast(1).map { Turn(it.role != "assistant", it.content) }
        return Parts(sys.ifBlank { null }, history, rest.last().content)
    }

    /** 粗略估算词元数：中日韩文字一个字约一个词元，其他文字约 3.5 个字符一个词元 */
    fun estimateTokens(s: String): Int {
        var cjk = 0
        var other = 0
        for (ch in s) {
            if (Character.UnicodeScript.of(ch.code).let { it == Character.UnicodeScript.HAN || it == Character.UnicodeScript.HIRAGANA ||
                    it == Character.UnicodeScript.KATAKANA || it == Character.UnicodeScript.HANGUL }) cjk++ else other++
        }
        return cjk + (other / 3.5).toInt() + 1
    }

    private fun total(p: Parts): Int =
        estimateTokens(p.system.orEmpty()) + estimateTokens(p.last) + p.history.sumOf { estimateTokens(it.text) + 4 }

    /** A0：这次送进模型的材料大小（估算词元数），诊断日志用；和 [fit] 内部用的是同一个估算逻辑 */
    fun materialTokens(p: Parts): Int = total(p)

    /**
     * 放进 [contextTokens] 里（还要给回答留 [maxOutput]）：
     * 先从最早的对话开始丢；还放不下，就把最长的那段（系统提示或这次的提问，通常是书里的原文）从中间裁掉一截。
     */
    fun fit(parts: Parts, contextTokens: Int, maxOutput: Int): Parts {
        val budget = (contextTokens - maxOutput - MARGIN).coerceAtLeast(256)
        var p = parts
        while (total(p) > budget && p.history.isNotEmpty()) p = p.copy(history = p.history.drop(if (p.history.size >= 2) 2 else 1))
        var guard = 0
        while (total(p) > budget && guard++ < 8) {
            val over = total(p) - budget
            val sysLen = estimateTokens(p.system.orEmpty())
            val lastLen = estimateTokens(p.last)
            p = if (sysLen >= lastLen && p.system != null) p.copy(system = cutMiddle(p.system!!, over))
            else p.copy(last = cutMiddle(p.last, over))
        }
        return p
    }

    /** 从中间去掉大约 [overTokens] 个词元的内容，前后都留着（开头的要求和结尾的问题都重要） */
    fun cutMiddle(s: String, overTokens: Int): String {
        if (s.length < 8) return s
        val ratio = s.length.toDouble() / estimateTokens(s).coerceAtLeast(1)
        val cutChars = ((overTokens.coerceAtLeast(0) + 32) * ratio).toInt().coerceAtLeast(1)
        // 要裁的比整段还多：只留开头四分之一（通常是要求和背景）
        if (cutChars >= s.length - 4) return s.take(s.length / 4)
        val keep = s.length - cutChars
        val head = keep * 2 / 3
        val tail = keep - head
        return s.take(head) + "\n……（中间内容太长，已省略）……\n" + s.takeLast(tail)
    }

    /** 显卡上出错、而且还一个字都没出来：改用处理器重来一次（出了一部分再换会重复，不重来） */
    fun shouldRetryOnCpu(onGpu: Boolean, gotText: Boolean, alreadyRetried: Boolean): Boolean = onGpu && !gotText && !alreadyRetried

    /** 错误转中文；[availMem] 是加载前读到的可用内存（读不到时传 Long.MAX_VALUE） */
    fun friendly(e: Throwable, model: LocalModel, availMem: Long): String {
        val m = (e.message.orEmpty() + " " + (e.cause?.message.orEmpty())).lowercase()
        return when {
            e is UnsatisfiedLinkError || m.contains("dlopen") || m.contains("couldn't find \"liblitertlm") ->
                "这台手机用不了本机模型（缺少运行库），请改用在线服务"
            e is OutOfMemoryError || m.contains("out of memory") || Regex("\\boom\\b").containsMatchIn(m) || m.contains("failed to allocate") ->
                if (!LocalModels.memoryEnough(availMem, model))
                    "手机可用内存不够（${model.label}建议约${ModelSizes.gbText(model.minRamBytes)}，现在只有${ModelSizes.gbText(availMem)}）：关掉一些应用后再试，或在设置里改用 Gemma 4 E2B"
                else "手机内存不够，关掉一些应用后再试"
            m.contains("opencl") -> "显卡用不了本机模型，已改用处理器（会慢一些）"
            m.contains("no such file") || m.contains("not found") && m.contains("model") || m.contains("enoent") ->
                "本机模型文件不见了：请在「设置 → AI 助手 → 本机模型」里重新下载或导入"
            m.contains("too long") || m.contains("exceed") || m.contains("max_num_tokens") || m.contains("context") && m.contains("full") ->
                "这次的内容太长，本机模型放不下：少选一些文字，或者改用在线服务"
            m.contains("cancel") -> "已停止"
            else -> "本机模型出错：${e.message ?: e.javaClass.simpleName}"
        }
    }
}
