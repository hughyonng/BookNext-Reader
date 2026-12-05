package com.booknext.app.ai

import com.booknext.app.localai.LocalLlm
import com.booknext.app.offline.OfflineTranslator
import com.booknext.app.offline.TrEngine
import javax.inject.Inject
import javax.inject.Singleton

/** 进入阅读页时该不该预热、预热谁（A7 第①项） */
enum class WarmupTarget { NONE, LOCAL_AI, HUNYUAN }

/**
 * 预热策略（纯逻辑，可单元测试）：按当前页面上各处已经选好的「AI 引擎」判断。
 * 本机模型是全局唯一的（同一时刻只保留一个大模型，见 LocalRuntimeCoordinator），所以不能见到
 * 「本机」就无差别预热——要按优先级只选一个：
 * 1. 解读页或 AI 读书页选了离线 AI（这是本项目这一轮的重点场景）→ 预热本机 AI（Gemma / Qwen）；
 * 2. 否则翻译页或双语对照选了混元翻译 → 预热混元；
 * 3. 都不是本机 / 离线 → 不预热，避免白白加载一个用户这次大概率不会用的模型。
 */
object WarmupPlanner {
    fun plan(
        explainSource: AiSource,
        bookSource: AiSource,
        engine: TrEngine,
        bilingualEngine: TrEngine,
        localUsesGpu: Boolean = false,
    ): WarmupTarget = when {
        (explainSource == AiSource.LOCAL || bookSource == AiSource.LOCAL) && !localUsesGpu -> WarmupTarget.LOCAL_AI
        engine == TrEngine.HUNYUAN || bilingualEngine == TrEngine.HUNYUAN -> WarmupTarget.HUNYUAN
        else -> WarmupTarget.NONE
    }
}

/** 打开书时调用一次，按 [WarmupPlanner] 的判断触发对应的预热；两个预热方法本身都是 fire-and-forget，不阻塞阅读页加载。 */
@Singleton
class AiWarmup @Inject constructor(
    private val settings: AiSettings,
    private val local: LocalLlm,
    private val offline: OfflineTranslator,
) {
    fun warmUpForReading() {
        val target = WarmupPlanner.plan(
            explainSource = AiSource.of(settings.explainSource),
            bookSource = AiSource.of(settings.bookSource),
            engine = TrEngine.of(settings.engine),
            bilingualEngine = TrEngine.of(settings.bilingualEngine),
            // LiteRT GPU 初始化会和阅读页绘制争用显卡 fence，点开 AI 读书时可能直接 ANR。
            // GPU 模型只在用户真正发起请求时加载；阅读页只预热不会占显卡的处理器模型。
            localUsesGpu = settings.localComputeMode.useGpu(local.model),
        )
        when (target) {
            WarmupTarget.LOCAL_AI -> local.warmUp()
            WarmupTarget.HUNYUAN -> offline.warmUp()
            WarmupTarget.NONE -> {}
        }
    }
}
