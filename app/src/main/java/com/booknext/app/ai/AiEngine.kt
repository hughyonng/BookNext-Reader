package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 统一的「流式生成」接口：AI 解读、问这本书、章节工具都只认它。
 * 现在只有云端（用户自己填 Key 的 OpenAI 兼容服务）；以后的本机模型（LiteRT-LM + Gemma）实现同一个接口接进来即可。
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

/** 选哪个引擎：以后加本机模型时，在这里按设置返回本机或云端 */
@Singleton
class AiEngine @Inject constructor(
    private val settings: AiSettings,
    private val client: AiClient,
) {
    /** 现在能不能用 AI（只看配置是否齐全，不保证一定连得上） */
    val usable: Boolean get() = settings.config.value.usable

    /** 解读 / 问书 / 章节工具用的生成器 */
    fun chat(): TextGenerator {
        val cfg = settings.config.value
        if (!cfg.usable) return UnavailableGenerator("还没有连接 AI 助手：请先在「我的 → 设置 → AI 助手」里连接")
        return CloudGenerator(
            client,
            AiClient.Target(cfg.baseUrl, settings.key(), cfg.model),
            label = "${cfg.provider.name} · ${cfg.model}",
            cacheTag = cfg.provider.id + "/" + cfg.model,
        )
    }
}
