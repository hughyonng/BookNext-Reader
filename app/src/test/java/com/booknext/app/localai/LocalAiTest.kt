package com.booknext.app.localai

import com.booknext.app.offline.SamplerDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.EngineMigration
import com.booknext.app.ai.ChatMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 本机 AI（第 3 轮第 8 项，LiteRT-LM + Gemma 4）的纯逻辑：模型清单、消息拆分、裁剪、显卡回退、错误提示、就绪判断 */
class LocalAiTest {

    // ── 模型清单 ──
    @Test fun defaultIsE4B() {
        assertEquals(LocalModels.E4B, LocalModels.ALL.first())
        assertTrue(LocalModels.E4B.recommended)
        assertFalse(LocalModels.E2B.recommended)
        assertEquals(LocalModels.E4B, LocalModels.chosen(null))
        assertEquals(LocalModels.E4B, LocalModels.chosen("不存在的模型"))
        assertEquals(LocalModels.E2B, LocalModels.chosen("gemma4-e2b"))
    }

    @Test fun catalogMatchesVerifiedFiles() {
        // 2026-11-26 从 Hugging Face / 魔搭核对的数（两边一样）
        assertEquals("gemma-4-E4B-it.litertlm", LocalModels.E4B.fileName)
        assertEquals(3_659_530_240L, LocalModels.E4B.sizeBytes)
        assertEquals("0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0", LocalModels.E4B.sha256)
        assertEquals("gemma-4-E2B-it.litertlm", LocalModels.E2B.fileName)
        assertEquals(2_588_147_712L, LocalModels.E2B.sizeBytes)
        assertEquals("181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c", LocalModels.E2B.sha256)
        assertEquals("https://modelscope.cn/models/litert-community/gemma-4-E4B-it-litert-lm/resolve/master/gemma-4-E4B-it.litertlm",
            LocalModels.E4B.sources[0].url)
        assertEquals("https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            LocalModels.E4B.sources[1].url)
        assertEquals("qwen3.5-4b-q4km", LocalModels.QWEN4.id)
        assertEquals("Qwen3.5-4B-Q4_K_M.gguf", LocalModels.QWEN4.fileName)
        assertEquals(2_740_937_888L, LocalModels.QWEN4.sizeBytes)
        assertEquals("00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4", LocalModels.QWEN4.sha256)
        assertEquals(LocalBackend.LLAMA_CPP, LocalModels.QWEN4.backend)
        assertEquals("qwen3.5-9b-q4km", LocalModels.QWEN9.id)
        assertEquals(5_680_522_464L, LocalModels.QWEN9.sizeBytes)
        assertEquals("03b74727a860a56338e042c4420bb3f04b2fec5734175f4cb9fa853daf52b7e8", LocalModels.QWEN9.sha256)
        assertEquals(
            "https://modelscope.cn/models/unsloth/Qwen3.5-4B-GGUF/resolve/master/Qwen3.5-4B-Q4_K_M.gguf",
            LocalModels.QWEN4.sources[0].url,
        )
        assertEquals(
            "https://huggingface.co/unsloth/Qwen3.5-9B-GGUF/resolve/main/Qwen3.5-9B-Q4_K_M.gguf",
            LocalModels.QWEN9.sources[1].url,
        )
    }

    @Test fun qwenBackendAndDeviceGuards() {
        assertEquals(com.booknext.app.offline.ModelFormat.GGUF, LocalModels.QWEN4.format)
        assertEquals(com.booknext.app.offline.ModelFormat.LITERTLM, LocalModels.E4B.format)
        assertEquals(4, LocalModels.llamaThreads(8))
        assertEquals(4, LocalModels.llamaThreads(12))
        assertEquals(4, LocalModels.llamaThreads(6))
        assertEquals(2, LocalModels.llamaThreads(2))
        assertTrue(LocalModels.deviceBlockReason(LocalModels.QWEN9, 8L shl 30)!!.contains("8 GB"))
        assertNull(LocalModels.deviceBlockReason(LocalModels.QWEN9, 11L shl 30))
        assertTrue(LocalModels.deviceWarning(LocalModels.QWEN9, 11L shl 30)!!.contains("12 GB"))
        assertNull(LocalModels.deviceWarning(LocalModels.QWEN9, 15L shl 30))
    }

    @Test fun localRuntimeCoordinatorReleasesTheOtherOwner() = runBlocking {
        val coordinator = LocalRuntimeCoordinator()
        var localReleased = 0
        var offlineReleased = 0
        var localLoaded = false
        var offlineLoaded = true
        coordinator.register(LocalRuntimeOwner.LOCAL_AI, { localLoaded }) { localReleased++ }
        coordinator.register(LocalRuntimeOwner.OFFLINE_TRANSLATION, { offlineLoaded }) { offlineReleased++ }

        coordinator.acquire(LocalRuntimeOwner.LOCAL_AI)
        assertEquals(0, localReleased)
        assertEquals(1, offlineReleased)

        localLoaded = true
        offlineLoaded = false
        coordinator.acquire(LocalRuntimeOwner.OFFLINE_TRANSLATION)
        assertEquals(1, localReleased)
        assertEquals(1, offlineReleased)
    }

    @Test fun localRuntimeCoordinatorSkipsUnloadedOwner() = runBlocking {
        val coordinator = LocalRuntimeCoordinator()
        var released = 0
        coordinator.register(LocalRuntimeOwner.OFFLINE_TRANSLATION, { false }) { released++ }
        coordinator.acquire(LocalRuntimeOwner.LOCAL_AI)
        assertEquals(0, released)
    }

    @Test fun qwenPromptUsesChatMlAndClosesThinking() {
        val parts = LocalPrompt.Parts("只输出译文", emptyList(), "Hello")
        val prompt = QwenChatPrompt.fullPrompt(parts)
        assertTrue(prompt.startsWith("<|im_start|>system\n"))
        assertTrue(prompt.contains("<|im_start|>user\nHello<|im_end|>"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
        assertEquals("你好", QwenChatPrompt.clean("<think>\n思考\n</think>\n\n你好<|im_end|>"))
        assertEquals("上半", QwenChatPrompt.clean("上半<think>未结束"))
    }

    @Test fun qwenVisiblePrefixShowsFirstCharactersWithoutWaitingFor32() {
        assertEquals("你", QwenChatPrompt.visiblePrefix("你", force = false))
        assertEquals("你好", QwenChatPrompt.visiblePrefix("你好<|im_", force = false))
        assertEquals("你好", QwenChatPrompt.visiblePrefix("你好<|im_end|>", force = false))
        assertEquals("小于号", QwenChatPrompt.visiblePrefix("小于号<", force = false))
        assertEquals("", QwenChatPrompt.visiblePrefix("<think>", force = false))
    }

    @Test fun memoryHintOnly() {
        assertTrue(LocalModels.memoryEnough(16L shl 30, LocalModels.E4B))
        assertFalse(LocalModels.memoryEnough(1L shl 30, LocalModels.E4B))
    }

    @Test fun localComputeModeDefaultsToStableAndGpuIsOptInForGemmaOnly() {
        assertEquals(LocalComputeMode.STABLE, LocalComputeMode.of(null))
        assertEquals(LocalComputeMode.STABLE, LocalComputeMode.of("unknown"))
        assertEquals(LocalComputeMode.FAST, LocalComputeMode.of("fast"))
        assertFalse(LocalComputeMode.STABLE.useGpu(LocalModels.E4B))
        assertTrue(LocalComputeMode.FAST.useGpu(LocalModels.E4B))
        assertFalse(LocalComputeMode.FAST.useGpu(LocalModels.QWEN4))
    }

    // ── A0 第②步：Qwen 上下文大小开关 ──
    @Test fun qwenContextModeDefaultsToStandard() {
        assertEquals(QwenContextMode.STANDARD, QwenContextMode.of(null))
        assertEquals(QwenContextMode.STANDARD, QwenContextMode.of("unknown"))
        assertEquals(QwenContextMode.LARGE, QwenContextMode.of("large"))
        assertEquals(4096, QwenContextMode.STANDARD.tokens)
        assertEquals(8192, QwenContextMode.LARGE.tokens)
    }

    @Test fun effectiveContextTokensOnlyOverridesLlamaCppModels() {
        // Qwen（llama.cpp）按设置覆盖
        assertEquals(4096, LocalModels.effectiveContextTokens(LocalModels.QWEN4, QwenContextMode.STANDARD))
        assertEquals(8192, LocalModels.effectiveContextTokens(LocalModels.QWEN4, QwenContextMode.LARGE))
        assertEquals(8192, LocalModels.effectiveContextTokens(LocalModels.QWEN9, QwenContextMode.LARGE))
        // Gemma（LiteRT-LM）固定用模型自带的值，不受这个设置影响
        assertEquals(LocalModels.E4B.contextTokens, LocalModels.effectiveContextTokens(LocalModels.E4B, QwenContextMode.STANDARD))
        assertEquals(LocalModels.E4B.contextTokens, LocalModels.effectiveContextTokens(LocalModels.E4B, QwenContextMode.LARGE))
    }

    // ── 消息拆分 ──
    @Test fun splitSystemHistoryLast() {
        val p = LocalPrompt.split(listOf(
            ChatMessage("system", "你是读书助手"),
            ChatMessage("user", "这句话什么意思？"),
            ChatMessage("assistant", "意思是……"),
            ChatMessage("system", "回答要简短"),
            ChatMessage("user", "再举个例子"),
        ))
        assertEquals("你是读书助手\n\n回答要简短", p.system)
        assertEquals(2, p.history.size)
        assertTrue(p.history[0].fromUser)
        assertFalse(p.history[1].fromUser)
        assertEquals("再举个例子", p.last)
    }

    @Test fun splitEmptyAndNoSystem() {
        val e = LocalPrompt.split(emptyList())
        assertNull(e.system); assertEquals("", e.last); assertTrue(e.history.isEmpty())
        val one = LocalPrompt.split(listOf(ChatMessage("user", "你好"), ChatMessage("user", "  ")))
        assertNull(one.system); assertEquals("你好", one.last); assertTrue(one.history.isEmpty())
    }

    // ── 放进上下文 ──
    @Test fun tokenEstimate() {
        assertTrue(LocalPrompt.estimateTokens("天下大势分久必合") in 8..10)
        val en = LocalPrompt.estimateTokens("The quick brown fox jumps over the lazy dog")
        assertTrue(en in 10..16)
    }

    @Test fun fitKeepsShortPromptsUnchanged() {
        val p = LocalPrompt.Parts("系统", listOf(LocalPrompt.Turn(true, "问"), LocalPrompt.Turn(false, "答")), "最后一问")
        assertEquals(p, LocalPrompt.fit(p, 8192, 1536))
    }

    @Test fun fitDropsOldHistoryFirstThenCutsMiddle() {
        val long = "字".repeat(9000)
        val p = LocalPrompt.Parts("要求", listOf(LocalPrompt.Turn(true, "旧问题" + "很".repeat(3000)), LocalPrompt.Turn(false, "旧回答")), long + "最后的问题？")
        val f = LocalPrompt.fit(p, 8192, 1536)
        assertTrue("旧对话先丢掉", f.history.isEmpty())
        assertTrue(f.last.contains("已省略"))
        assertTrue("结尾的问题还在", f.last.endsWith("最后的问题？"))
        val total = LocalPrompt.estimateTokens(f.system.orEmpty()) + LocalPrompt.estimateTokens(f.last)
        assertTrue("裁完放得下：$total", total <= 8192 - 1536)
    }

    @Test fun cutMiddleShortStringUntouched() {
        assertEquals("短", LocalPrompt.cutMiddle("短", 100))
        val s = "开头" + "中".repeat(1000) + "结尾"
        val c = LocalPrompt.cutMiddle(s, 500)
        assertTrue(c.startsWith("开头")); assertTrue(c.endsWith("结尾")); assertTrue(c.length < s.length)
    }

    // ── 显卡 → 处理器 ──
    @Test fun retryOnCpuOnlyWhenGpuFailedBeforeAnyText() {
        assertTrue(LocalPrompt.shouldRetryOnCpu(onGpu = true, gotText = false, alreadyRetried = false))
        assertFalse(LocalPrompt.shouldRetryOnCpu(onGpu = true, gotText = true, alreadyRetried = false))    // 已经出字：不重来
        assertFalse(LocalPrompt.shouldRetryOnCpu(onGpu = false, gotText = false, alreadyRetried = false))  // 本来就是处理器
        assertFalse(LocalPrompt.shouldRetryOnCpu(onGpu = true, gotText = false, alreadyRetried = true))    // 只重来一次
    }

    // ── 错误提示 ──
    @Test fun friendlyErrors() {
        val m = LocalModels.E4B
        assertTrue(LocalPrompt.friendly(RuntimeException("Can not find OpenCL library on this device"), m, Long.MAX_VALUE).contains("显卡"))
        assertTrue(LocalPrompt.friendly(UnsatisfiedLinkError("dlopen failed"), m, Long.MAX_VALUE).contains("用不了本机模型"))
        val oom = LocalPrompt.friendly(OutOfMemoryError(), m, 1L shl 30)
        assertTrue(oom.contains("内存不够")); assertTrue(oom.contains("E2B"))
        assertTrue(LocalPrompt.friendly(IllegalStateException("input exceeds max_num_tokens"), m, Long.MAX_VALUE).contains("太长"))
        assertTrue(LocalPrompt.friendly(IllegalStateException("weird"), m, Long.MAX_VALUE).startsWith("本机模型出错"))
    }

    // ── AI 能不能用（AiConfig，第八批：按页面上选的在线 AI / 离线 AI 看） ──
    @Test fun usableFollowsSource() {
        val cloudOff = AiConfig()   // 默认硅基流动、没有 Key
        assertFalse(cloudOff.usable(AiSource.CLOUD))
        assertTrue(AiConfig(hasKey = true).usable(AiSource.CLOUD))
        assertFalse("离线 AI：模型没下载", AiConfig(hasKey = true, localReady = false).usable(AiSource.LOCAL))
        assertTrue("离线 AI：模型就绪，没有 Key 也能用", AiConfig(localReady = true, localLabel = "Gemma 4 E4B").usable(AiSource.LOCAL))
        assertFalse("选了在线 AI 就只看在线服务", AiConfig(localReady = true).usable(AiSource.CLOUD))
        assertEquals("本机 Gemma 4 E4B", AiConfig(localReady = true, localLabel = "Gemma 4 E4B").label(AiSource.LOCAL))
        assertEquals("硅基流动 · Qwen/Qwen2.5-7B-Instruct", AiConfig(model = "Qwen/Qwen2.5-7B-Instruct").label(AiSource.CLOUD))
        assertEquals(AiSource.LOCAL, AiSource.of("local"))
        assertEquals(AiSource.CLOUD, AiSource.of(null)); assertEquals(AiSource.CLOUD, AiSource.of("nope"))
    }

    // ── 升级：去掉「用本机模型」「优先用离线翻译」两个开关后，老设置换成页面上的选择 ──
    @Test fun migrateOldSwitches() {
        fun m(old: String?, useLocal: Boolean = false, localReady: Boolean = false, cloud: Boolean = false, prefer: Boolean = false) =
            EngineMigration.translateEngine(old, useLocal, localReady, cloud, prefer)
        assertEquals("新装：通用翻译", "general", m(null))
        assertEquals("连好了在线 AI", "cloud", m("ai", cloud = true))
        assertEquals("开着本机模型且已下载", "local", m("ai", useLocal = true, localReady = true, cloud = true))
        assertEquals("开着本机模型但没下载：以前实际用的是在线翻译", "general", m("ai", useLocal = true, cloud = true))
        assertEquals("没配 AI：以前实际用的是在线翻译", "general", m("ai"))
        assertEquals("开着优先用离线翻译", "hunyuan", m("ai", cloud = true, prefer = true))
        assertEquals("hunyuan", m("offline"))
        assertEquals("general", m("online")); assertEquals("general", m("google"))
        assertEquals("已经是新值就不动", "local", m("local"))
        assertEquals("local", EngineMigration.aiSource(true))
        assertEquals("cloud", EngineMigration.aiSource(false))
    }

    // ── A7 第①项：预热之后，空闲自动释放 ──
    @Test fun idleReleaseShouldReleaseLogic() {
        assertFalse(IdleRelease.shouldRelease(elapsedMillis = 0))
        assertFalse(IdleRelease.shouldRelease(elapsedMillis = IdleRelease.DEFAULT_IDLE_MILLIS - 1))
        assertTrue(IdleRelease.shouldRelease(elapsedMillis = IdleRelease.DEFAULT_IDLE_MILLIS))
        assertTrue(IdleRelease.shouldRelease(elapsedMillis = IdleRelease.DEFAULT_IDLE_MILLIS + 1000))
        // 自定义时长
        assertFalse(IdleRelease.shouldRelease(elapsedMillis = 40, idleMillis = 50))
        assertTrue(IdleRelease.shouldRelease(elapsedMillis = 50, idleMillis = 50))
    }

    @Test fun idleReleaseFiresAfterIdleWithoutTouch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        var released = 0
        val idle = IdleRelease(scope, idleMillis = 30) { released++ }
        idle.idle()
        kotlinx.coroutines.delay(100)
        assertEquals(1, released)
    }

    @Test fun idleReleaseTouchCancelsPendingRelease() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        var released = 0
        val idle = IdleRelease(scope, idleMillis = 30) { released++ }
        idle.idle()
        kotlinx.coroutines.delay(10)
        idle.touch()  // 在倒计时触发前「又有新请求进来」，应该取消掉这次倒计时
        kotlinx.coroutines.delay(60)
        assertEquals("touch 之后不该再触发释放", 0, released)
    }

    @Test fun idleReleaseCancelPendingStopsIt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        var released = 0
        val idle = IdleRelease(scope, idleMillis = 20) { released++ }
        idle.idle()
        idle.cancelPending()
        kotlinx.coroutines.delay(60)
        assertEquals(0, released)
    }

    // ── A7 第③项：采样参数从硬编码改成可传参，默认值必须和原来写死的完全一样（行为不变） ──
    @Test fun samplerDefaultsMatchOriginalHardcodedValues() {
        assertEquals(0.7f, SamplerDefaults.TEMPERATURE)
        assertEquals(20, SamplerDefaults.TOP_K)
        assertEquals(0.6f, SamplerDefaults.TOP_P)
        assertEquals(1.05f, SamplerDefaults.REPEAT_PENALTY)
    }

    // ── A0：诊断日志用的材料量读数（纯函数，不碰数据库/网络） ──
    @Test fun materialTokensMatchesFitBudget() {
        val p = LocalPrompt.Parts("系统", listOf(LocalPrompt.Turn(true, "问")), "最后一问")
        // 和 estimateTokens 的口径一致：系统 + 历史（每轮+4）+ 最后一问
        val expected = LocalPrompt.estimateTokens("系统") + LocalPrompt.estimateTokens("问") + 4 + LocalPrompt.estimateTokens("最后一问")
        assertEquals(expected, LocalPrompt.materialTokens(p))
    }

    // ── Gemma 采样参数的命名常量：和 answer() 签名原来写死的匿名默认值完全一致（A0 加日志前先核对不变）──
    @Test fun liteRtDefaultsMatchOriginalHardcodedValues() {
        assertEquals(0.8, LiteRtRuntime.DEFAULT_TEMPERATURE, 0.0)
        assertEquals(64, LiteRtRuntime.DEFAULT_TOP_K)
        assertEquals(0.95, LiteRtRuntime.DEFAULT_TOP_P, 0.0)
    }

    // ── A0：轻量复读检测（只扫文字、不碰生成逻辑） ──
    @Test fun repeatDetectorFindsSameCharRun() {
        val hits = RepeatDetector.scan("前情提要。。。。。。后面还有")
        assertEquals(1, hits.size)
        assertEquals("same_char", hits[0].kind)
        assertEquals("。", hits[0].snippet)
        assertEquals(6, hits[0].repeats)
    }

    @Test fun repeatDetectorFindsRepeatedPhrase() {
        val hits = RepeatDetector.scan("开头说的话说的话说的话说的话结尾")
        assertTrue(hits.any { it.kind == "phrase" && it.snippet == "说的话" && it.repeats == 4 })
    }

    @Test fun repeatDetectorIgnoresNormalText() {
        assertTrue(RepeatDetector.scan("这是一段正常的文字，没有任何复读现象。").isEmpty())
        assertTrue(RepeatDetector.scan("").isEmpty())
    }

    @Test fun repeatDetectorBelowThresholdDoesNotHit() {
        // 同字符只有 5 次，差一次不到阈值 6
        assertTrue(RepeatDetector.scan("正常文字。。。。。继续").isEmpty())
    }

    @Test fun repeatDetectorSummarizeReturnsNullWhenClean() {
        assertNull(RepeatDetector.summarize("一切正常，没有问题"))
        assertTrue(RepeatDetector.summarize("啊啊啊啊啊啊啊")!!.contains("same_char"))
    }
}
