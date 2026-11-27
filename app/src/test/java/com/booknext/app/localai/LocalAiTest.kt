package com.booknext.app.localai

import com.booknext.app.ai.AiConfig
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.EngineMigration
import com.booknext.app.ai.ChatMessage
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
    }

    @Test fun memoryHintOnly() {
        assertTrue(LocalModels.memoryEnough(16L shl 30, LocalModels.E4B))
        assertFalse(LocalModels.memoryEnough(1L shl 30, LocalModels.E4B))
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
}
