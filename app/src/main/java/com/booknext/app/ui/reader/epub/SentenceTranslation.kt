package com.booknext.app.ui.reader.epub

import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.Prompts

/**
 * D6～D7 重新设计（阶段三）：句级翻译请求/校验协调逻辑。
 *
 * 这是一个不含网络调用的纯 Kotlin 协调器：持有 AiClient 的上层按下面的顺序调用：
 * 1. 用 [buildMessages] 发第一次请求，拿到模型原始返回后用 [validate] 校验。
 * 2. 校验通过（非 null）：这批句子全部按 `explicit_sentence` 写入句级缓存
 *    （见 [com.booknext.app.data.local.db.BilingualSentenceTranslationEntity.explicit]）。
 * 3. 校验失败（null）：用 [buildRetryMessages] 再发一次（同样的句子列表，提示语额外强调编号
 *    对齐），再用 [validate] 校验一次。
 * 4. 重试结果仍然校验失败：整批句子标记为 [Outcome.Pending]，不写入任何缓存，这一批句子的
 *    译文暂不显示，不猜不拆——绝不像旧实现 `BilingualSentence.align()` 那样按比例硬拆模型
 *    返回的文本去凑数（那正是设计文档第二节指出的根因之一：历史句级缓存混有拆分凑数的脏
 *    数据）。这个协调器里永远不会出现，也不应该出现类似 align() 的函数。
 *
 * [finalize] 把上面 1～4 步打包成一个纯函数，方便单测；真实调用点（持有网络客户端的上层）
 * 按同样的步骤分两次发请求，再把两次的原始返回一起交给 [finalize] 做最终判定。
 */
object SentenceTranslation {

    sealed class Outcome {
        data class Done(val translations: List<String>) : Outcome()
        data object Pending : Outcome()
    }

    /** 首次请求的消息；[sentences] 必须是 [BilingualSentence.split] 的结果，不要自己再切一遍。 */
    fun buildMessages(paragraphText: String, sentences: List<String>, target: String): List<ChatMessage> =
        Prompts.translateSentenceMessages(paragraphText, sentences, target)

    /** 重试请求的消息：额外强调句数和编号要求，降低模型重复犯同一个错误的概率。 */
    fun buildRetryMessages(paragraphText: String, sentences: List<String>, target: String): List<ChatMessage> {
        val base = Prompts.translateSentenceMessages(paragraphText, sentences, target)
        val system = base[0].content +
            "\n上一次的结果编号或数量不对，这次请逐条核对：一共有 ${sentences.size} 句，" +
            "输出也必须是 ${sentences.size} 个 <<<编号>>> 块，一个不能多，一个不能少，编号必须从 1 连续到 ${sentences.size}。"
        return listOf(ChatMessage("system", system), base[1])
    }

    /** 校验一次模型响应是否和 [expectedCount] 对齐；对齐返回按顺序排好的译文列表，否则返回 null。 */
    fun validate(raw: String, expectedCount: Int): List<String>? =
        Prompts.parseBatchTranslations(raw, expectedCount)

    /**
     * 两次机会用完后的最终判定：第一次对齐就用第一次；第一次不对齐但重试对齐就用重试结果；
     * 两次都不对齐则 [Outcome.Pending]——这里永远不存在第三条路径去猜或拆模型的文本。
     */
    fun finalize(firstRaw: String, retryRaw: String?, expectedCount: Int): Outcome {
        validate(firstRaw, expectedCount)?.let { return Outcome.Done(it) }
        retryRaw?.let { r -> validate(r, expectedCount)?.let { return Outcome.Done(it) } }
        return Outcome.Pending
    }
}
