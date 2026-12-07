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

    /**
     * 边生成边返回；最后一定以 Done 或 Failed 结束。
     * [temperature]（B3 新增）：不传就用这个来源原来的默认值（聊天/解读/翻译都不变）；
     * 像章节提取这种结构化任务需要更低的温度时才显式传，本机和在线都认这个参数。
     */
    fun stream(messages: List<ChatMessage>, maxTokens: Int? = null, temperature: Double? = null): Flow<AiChunk>

    /**
     * 可选的一次性完整响应。云端实现用它做结构化知识抽取，避免部分兼容接口的 SSE
     * 只返回结束标记却不返回 delta content；返回 null 表示该生成器只支持流式。
     */
    suspend fun complete(messages: List<ChatMessage>, maxTokens: Int? = null, temperature: Double? = null): Result<String>? = null
}

/** 云端 AI：AiClient + 当前 AiSettings 里选的服务、地址、模型和 Key */
class CloudGenerator(
    private val client: AiClient,
    private val target: AiClient.Target,
    override val label: String,
    override val cacheTag: String,
) : TextGenerator {
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> =
        client.stream(target, messages, maxTokens, temperature)

    override suspend fun complete(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Result<String> =
        runCatching {
            client.complete(target, messages, maxTokens ?: 2048, temperature ?: 0.4)
        }
}

/** 什么都做不了时的占位：直接返回失败（例如没配置 AI 时被误调用） */
class UnavailableGenerator(private val reason: String) : TextGenerator {
    override val label: String = "未连接"
    override val cacheTag: String = "none"
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flowOf(AiChunk.Failed(reason, false))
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
     * A2/A3：先过"这本书"的 AI 策略闸门（只管 AI 读书/解读这两类调用——翻译/双语对照走 translator()，不经过这里，
     * 不受这本书策略影响）。被挡住时和"没配置好"走同一条路径（UnavailableGenerator，仍会被网关记录），
     * 不自动换成另一个来源。
     */
    fun chat(src: AiSource, feature: String = "", bookKey: String = ""): TextGenerator {
        val policy = settings.bookPolicy(bookKey)
        val inner = if (policy.blocks(src)) UnavailableGenerator(bookPolicyBlockedReason(policy, src)) else chatInner(src)
        return if (feature.isBlank()) inner else GatewayGenerator(inner, feature, bookKey)
    }

    /**
     * 按来源选生成器的原始逻辑（不带本书策略闸门、不接网关）。[chat] 和 [translator] 的离线/未配置回退
     * 都基于它——[translator] 不该受本书策略影响（范围只管 AI 读书/解读），所以它绕过 [chat] 直接用这个。
     */
    private fun chatInner(src: AiSource): TextGenerator {
        val cfg = settings.config.value
        return if (src == AiSource.LOCAL) {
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
    }

    /** A3：这本书的策略挡住这个来源时给的原因文案，和 UI 上"去修改本书策略"的入口对应 */
    private fun bookPolicyBlockedReason(policy: BookAiPolicy, src: AiSource): String = when (policy) {
        BookAiPolicy.LOCAL_ONLY -> "这本书已设置为「仅本机」，不能用在线 AI；可以在上面换成离线 AI，或把本书 AI 策略改回「跟随全局」"
        BookAiPolicy.OFF -> "这本书已关闭 AI；可以在上面把本书 AI 策略改回「跟随全局」或「仅本机」"
        BookAiPolicy.FOLLOW_GLOBAL -> "" // 不会走到这里：FOLLOW_GLOBAL.blocks() 总是 false
    }

    /** AI 翻译 / 查词用的生成器：在线 AI 可以单独选一个翻译模型；离线 AI 和解读用同一个本机模型 */
    fun translator(src: AiSource, feature: String = "", bookKey: String = ""): TextGenerator {
        val cfg = settings.config.value
        if (src == AiSource.LOCAL || !cfg.cloudUsable) {
            val inner = chatInner(src)
            return if (feature.isBlank()) inner else GatewayGenerator(inner, feature, bookKey)
        }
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
