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

/**
 * 按页面上选的「AI 引擎」（在线 AI / 离线 AI，第八批）给出生成器：
 * 在线 AI 用设置里连好的在线服务，离线 AI 用设置里选好的本机模型；选中的那一类不能用时返回失败，不自动换成另一类。
 */
@Singleton
class AiEngine @Inject constructor(
    private val settings: AiSettings,
    private val client: AiClient,
    private val local: LocalLlm,
) {
    /** 这一类现在能不能用（在线看配置是否齐全，离线看模型是否下载好；都不保证一定成功） */
    fun usable(src: AiSource): Boolean = settings.config.value.usable(src)

    /**
     * 解读 / 问书 / 章节工具 / 追问 / 查词用的生成器。
     * [feature]（A1 统一请求网关用）标识这次是哪个场景，例如 "explain"/"ask_book"/"tool_points"；
     * 不关心网关记录的调用点可以不传，默认空字符串，网关仍会记录但 feature 列是空的。
     */
    fun chat(src: AiSource, feature: String = "", bookKey: String = ""): TextGenerator {
        val cfg = settings.config.value
        val inner = if (src == AiSource.LOCAL) {
            val av = local.availability()
            if (av.ready) local.generator() else UnavailableGenerator(av.reason ?: "离线 AI 还不能用")
        } else if (!cfg.cloudUsable) {
            UnavailableGenerator("在线 AI 还没连接：请在「我的 → 设置 → AI 助手」里连接你自己的 AI 服务，或改用离线 AI")
        } else {
            CloudGenerator(
                client,
                AiClient.Target(cfg.baseUrl, settings.key(), cfg.model),
                label = "${cfg.provider.name} · ${cfg.model}",
                cacheTag = cfg.provider.id + "/" + cfg.model,
            )
        }
        return if (feature.isBlank()) inner else GatewayGenerator(inner, feature, bookKey)
    }

    /** AI 翻译 / 查词用的生成器：在线 AI 可以单独选一个翻译模型；离线 AI 和解读用同一个本机模型 */
    fun translator(src: AiSource, feature: String = "", bookKey: String = ""): TextGenerator {
        val cfg = settings.config.value
        if (src == AiSource.LOCAL || !cfg.cloudUsable) return chat(src, feature, bookKey)
        val m = cfg.effectiveTranslateModel
        val inner = CloudGenerator(
            client,
            AiClient.Target(cfg.baseUrl, settings.key(), m),
            label = "${cfg.provider.name} · $m",
            cacheTag = cfg.provider.id + "/" + m,
        )
        return if (feature.isBlank()) inner else GatewayGenerator(inner, feature, bookKey)
    }
}
