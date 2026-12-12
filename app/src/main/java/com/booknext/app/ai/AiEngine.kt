package com.booknext.app.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CancellationException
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

    /** 是否是设备内模型。批次策略不能再靠模型名里有没有 Qwen 猜来源。 */
    val isLocal: Boolean get() = false

    /** 知识抽取单次输入的安全字符预算。 */
    val inputCharLimit: Int get() = 12_000

    /** 单次输出 token 上限，供动态 max_tokens 使用。 */
    val outputTokenLimit: Int get() = 6_000

    /** 知识库结构化抽取的单批章数上限。 */
    val knowledgeBatchSize: Int get() = 2

    /** 一个知识块包含的章节数。 */
    val knowledgeBlockChapters: Int get() = 10

    /** 知识库结构化抽取并发。 */
    val knowledgeConcurrency: Int get() = 1

    /** 知识库结构化抽取的每章输出预算。 */
    val knowledgeOutputTokensPerChapter: Int get() = 1_500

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
    private val provider: AiProvider,
    override val label: String,
    override val cacheTag: String,
    private val knowledgeTuning: KnowledgeTuning = KnowledgeTuning.defaultsFor(provider),
) : TextGenerator, ToolCallingGenerator {
    override val inputCharLimit: Int get() = knowledgeTuning.inputCharLimit
    override val outputTokenLimit: Int get() = knowledgeTuning.outputTokenLimit
    override val knowledgeBlockChapters: Int get() = knowledgeTuning.blockChapters
    override val knowledgeBatchSize: Int get() = knowledgeTuning.batchChapters
    override val knowledgeConcurrency: Int get() = knowledgeTuning.concurrency
    override val knowledgeOutputTokensPerChapter: Int get() = knowledgeTuning.outputTokensPerChapter

    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> =
        client.stream(target, messages, maxTokens, temperature)

    override val supportsToolCalling: Boolean = true
    override val toolTargetKey: String =
        "${provider.id}|${target.baseUrl}|${target.model}|native-tools-v1"

    override fun streamWithTools(
        messages: List<ChatMessage>,
        tools: List<AiToolSpec>,
        maxTokens: Int?,
        temperature: Double?,
    ): Flow<AiToolStreamChunk> =
        client.streamWithTools(target, messages, tools, maxTokens, temperature)

    override suspend fun complete(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Result<String> =
        try {
            Result.success(
            client.complete(target, messages, maxTokens ?: 2048, temperature ?: 0.4)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val code = generateSequence(e) { it.cause }
                .filterIsInstance<AiException>()
                .firstNotNullOfOrNull { it.httpCode }
            Result.failure(AiException(AiErrors.fromException(e), code, e))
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

    fun usable(selection: AiModelSelection): Boolean = when (selection.source) {
        AiSource.LOCAL -> local.availability(selection.localModelId).ready
        AiSource.CLOUD -> settings.providerById(selection.providerId)?.let { provider ->
            val cfg = settings.configFor(provider)
            cfg.cloudUsable
        } ?: false
    }

    /**
     * 解读 / 问书 / 章节工具 / 追问 / 查词用的生成器。
     * [feature]（A1 统一请求网关用）标识这次是哪个场景，例如 "explain"/"ask_book"/"tool_points"；
     * 不关心网关记录的调用点可以不传，默认空字符串，网关仍会记录但 feature 列是空的。
     * A2/A3：先过"这本书"的 AI 策略闸门（只管 AI 读书/解读这两类调用——翻译/双语对照走 translator()，不经过这里，
     * 不受这本书策略影响）。被挡住时和"没配置好"走同一条路径（UnavailableGenerator，仍会被网关记录），
     * 不自动换成另一个来源。
     */
    fun chat(src: AiSource, feature: String = "", bookKey: String = ""): TextGenerator {
        val cfg = settings.config.value
        val selection = if (src == AiSource.LOCAL) {
            AiModelSelection(
                source = AiSource.LOCAL,
                localModelId = com.booknext.app.localai.LocalModels.chosen(settings.localModelId).id,
            )
        } else {
            AiModelSelection(
                source = AiSource.CLOUD,
                providerId = cfg.provider.id,
                model = cfg.model,
            )
        }
        return chat(selection, feature, bookKey)
    }

    /** 页面选择的模型。设置页只负责配置，这里不依赖全局选中服务。 */
    fun chat(selection: AiModelSelection, feature: String = "", bookKey: String = ""): TextGenerator {
        val policy = settings.bookPolicy(bookKey)
        val inner = if (policy.blocks(selection.source)) {
            UnavailableGenerator(bookPolicyBlockedReason(policy, selection.source))
        } else {
            chatInner(selection)
        }
        return if (feature.isBlank()) inner else GatewayGenerator(inner, feature, bookKey)
    }

    /** 知识库只认页面/设置里单独选择的建库模型，不受聊天模型影响。 */
    fun knowledge(selection: AiModelSelection, feature: String = "", bookKey: String = ""): TextGenerator {
        val inner = chatInner(selection)
        return if (feature.isBlank()) inner else GatewayGenerator(inner, feature, bookKey)
    }

    /**
     * 按来源选生成器的原始逻辑（不带本书策略闸门、不接网关）。[chat] 和 [translator] 的离线/未配置回退
     * 都基于它——[translator] 不该受本书策略影响（范围只管 AI 读书/解读），所以它绕过 [chat] 直接用这个。
     */
    private fun chatInner(src: AiSource): TextGenerator {
        val cfg = settings.config.value
        val selection = if (src == AiSource.LOCAL) {
            AiModelSelection(
                source = AiSource.LOCAL,
                localModelId = com.booknext.app.localai.LocalModels.chosen(settings.localModelId).id,
            )
        } else {
            AiModelSelection(AiSource.CLOUD, cfg.provider.id, cfg.model, "")
        }
        return chatInner(selection)
    }

    private fun chatInner(selection: AiModelSelection): TextGenerator {
        if (selection.source == AiSource.LOCAL) {
            val av = local.availability(selection.localModelId)
            return if (av.ready) {
                local.generator(selection.localModelId)
            } else {
                UnavailableGenerator(av.reason ?: "本机模型还不能用")
            }
        }
        val provider = settings.providerById(selection.providerId)
            ?: return UnavailableGenerator("找不到这个在线服务，请到「设置 → AI 助手」重新配置")
        val cfg = settings.configFor(provider)
        if (!cfg.cloudUsable) {
            return UnavailableGenerator("${provider.name} 还没配置好，请到「设置 → AI 助手」填写 Key 和模型")
        }
        val model = selection.model.ifBlank { cfg.model }
        return CloudGenerator(
            client,
            AiClient.Target(
                cfg.baseUrl,
                settings.key(provider.id),
                model,
                cfg.effectiveThinkingBody,
            ),
            provider,
            label = "${provider.name} · $model",
            cacheTag = "${provider.id}/$model",
            knowledgeTuning = cfg.knowledgeTuning,
        )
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
            AiClient.Target(
                cfg.baseUrl,
                settings.key(),
                m,
                cfg.effectiveThinkingBody,
            ),
            cfg.provider,
            label = "${cfg.provider.name} · $m",
            cacheTag = cfg.provider.id + "/" + m,
            knowledgeTuning = cfg.knowledgeTuning,
        )
        return if (feature.isBlank()) inner else GatewayGenerator(inner, feature, bookKey)
    }
}
