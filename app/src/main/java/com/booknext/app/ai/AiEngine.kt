package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.booknext.app.localai.LocalLlm
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 统一的「流式生成」接口：AI 解读、问这本书、章节工具都只认它。
 * 两种实现：云端（用户自己填 Key 的 OpenAI 兼容服务，[CloudGenerator]）和本机模型（LiteRT-LM + Gemma 4，LocalGenerator）。
 */
interface TextGenerator {
    /** 显示给用户看的名字，例如「硅基流动 · Qwen/Qwen2.5-7B-Instruct」 */
    val label: String

    /** 缓存键里区分引擎和模型用 */
    val cacheTag: String

    /** 边生成边返回；最后一定以 Done 或 Failed 结束 */
    fun stream(messages: List<ChatMessage>, maxTokens: Int? = null): Flow<AiChunk>
}

/** 云端 AI：AiClient + 当前 AiSettings 里选的服务、地址、模型和 Key */
class CloudGenerator(
    private val client: AiClient,
    private val target: AiClient.Target,
    override val label: String,
    override val cacheTag: String,
) : TextGenerator {
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?): Flow<AiChunk> = client.stream(target, messages, maxTokens)
}

/** 什么都做不了时的占位：直接返回失败（例如没配置 AI 时被误调用） */
class UnavailableGenerator(private val reason: String) : TextGenerator {
    override val label: String = "未连接"
    override val cacheTag: String = "none"
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?): Flow<AiChunk> = flowOf(AiChunk.Failed(reason, false))
}

/** 选哪个引擎：AI 来源选了「本机模型」就用本机 Gemma（第 3 轮第 8 项），否则用在线服务 */
@Singleton
class AiEngine @Inject constructor(
    private val settings: AiSettings,
    private val client: AiClient,
    private val local: LocalLlm,
) {
    /** 现在能不能用 AI（在线服务看配置是否齐全，本机模型看模型是否已下载好；都不保证一定成功） */
    val usable: Boolean get() = settings.config.value.usable

    /** 解读 / 问书 / 章节工具 / 追问 / 查词用的生成器 */
    fun chat(): TextGenerator {
        val cfg = settings.config.value
        if (cfg.local) {
            val av = local.availability()
            return if (av.ready) local.generator() else UnavailableGenerator(av.reason ?: "本机模型还不能用")
        }
        if (!cfg.cloudUsable) return UnavailableGenerator("还没有连接 AI 助手：请先在「我的 → 设置 → AI 助手」里连接在线服务，或下载本机模型")
        return CloudGenerator(
            client,
            AiClient.Target(cfg.baseUrl, settings.key(), cfg.model),
            label = "${cfg.provider.name} · ${cfg.model}",
            cacheTag = cfg.provider.id + "/" + cfg.model,
        )
    }

    /** AI 翻译 / 查词用的生成器：在线服务可以单独选一个翻译模型；本机模式下和解读用同一个本机模型 */
    fun translator(): TextGenerator {
        val cfg = settings.config.value
        if (cfg.local) return chat()
        if (!cfg.cloudUsable) return chat()
        val m = cfg.effectiveTranslateModel
        return CloudGenerator(
            client,
            AiClient.Target(cfg.baseUrl, settings.key(), m),
            label = "${cfg.provider.name} · $m",
            cacheTag = cfg.provider.id + "/" + m,
        )
    }
}
