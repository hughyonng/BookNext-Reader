package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProvidersTest {
    @Test fun presetsComplete() {
        val ids = AiProviders.ALL.map { it.id }
        assertEquals(listOf(
            "siliconflow", "deepseek", "zhipu", "qwen", "kimi", "doubao", "ollama",
            "hunyuan", "stepfun", "mimo", "sensenova", "custom",
        ), ids)
        assertEquals(ids.size, ids.toSet().size)
        for (p in AiProviders.ALL) {
            if (p.id == "custom") continue
            assertTrue(p.name, p.baseUrl.startsWith("https://") || p.id == "ollama")
            assertTrue(p.name, p.keyUrl.startsWith("https://"))
            if (p.id != "doubao") assertTrue(p.name, p.defaultModel.isNotBlank())
            assertFalse(p.name, p.baseUrl.endsWith("/"))
        }
        assertEquals(4, AiProviders.ALL.count { it.common })
        assertFalse(AiProviders.OLLAMA.needsKey)
        assertEquals("接入点", AiProviders.DOUBAO.modelLabel)
        assertEquals("https://api.siliconflow.cn/v1", AiProviders.SILICONFLOW.baseUrl)
        assertEquals("glm-4.7-flash", AiProviders.ZHIPU.defaultModel)
        assertEquals("https://api.deepseek.com", AiProviders.DEEPSEEK.baseUrl)
        assertEquals("deepseek-flash", AiProviders.DEEPSEEK.defaultModel)
        assertEquals(AiProviders.KIMI, AiProviders.byId("kimi"))
        assertNull(AiProviders.byId("nope"))
    }

    // ── 2026-12-02 新增四家（混元/阶跃星辰/小米 MiMo/商汤日日新），核对记录见 AiProvider.kt 头部注释 ──
    @Test fun newPresetsFieldsCorrect() {
        assertEquals("https://tokenhub.tencentmaas.com/v1", AiProviders.HUNYUAN.baseUrl)
        assertEquals("hy4-flash", AiProviders.HUNYUAN.defaultModel)
        assertEquals("https://api.stepfun.com/v1", AiProviders.STEPFUN.baseUrl)
        assertEquals("https://api.xiaomimimo.com/v1", AiProviders.MIMO.baseUrl)
        assertEquals("https://token.sensenova.cn/v1", AiProviders.SENSENOVA.baseUrl)
        assertEquals("sensenova-6.8-flash-lite", AiProviders.SENSENOVA.defaultModel)
    }
}

class PromptsTest {
    @Test fun lookupBoundary() {
        assertTrue(Prompts.isLookup("书"))
        assertTrue(Prompts.isLookup("春风"))
        assertTrue(Prompts.isLookup("春风得意"))
        assertFalse(Prompts.isLookup("春风得意马"))
        assertFalse(Prompts.isLookup("好。"))
        assertTrue(Prompts.isLookup("serendipity"))
        assertTrue(Prompts.isLookup("take it easy"))
        assertFalse(Prompts.isLookup("take it easy now"))
        assertFalse(Prompts.isLookup("Hello world!"))
        assertFalse(Prompts.isLookup("   "))
        assertTrue(Prompts.isLookup("  ephemeral  "))
    }

    @Test fun autoTarget() {
        assertEquals("en", Prompts.autoTarget("今天天气很好", "auto"))
        assertEquals("zh-CN", Prompts.autoTarget("It is a fine day", "auto"))
        assertEquals("zh-CN", Prompts.autoTarget("こんにちは世界", "auto"))
        assertEquals("ja", Prompts.autoTarget("今天天气很好", "ja"))
        assertEquals(9, Prompts.LANGS.size)
    }

    @Test fun contextBeforeKeepsOnlyTail() {
        val before = "开头。" + "甲".repeat(3000) + "。最后一句话"
        val c = Prompts.contextBefore(before, 1500)
        assertTrue(c.length <= 1500)
        assertTrue(c.endsWith("最后一句话"))
        assertFalse(c.contains("开头"))
        assertEquals("短短的前文", Prompts.contextBefore("  短短的前文  "))
    }

    @Test fun explainDoesNotLeakLaterText() {
        val ctx = Prompts.BookCtx(title = "红楼梦", author = "曹雪芹", chapter = "第一回",
            before = "前" .repeat(2000) + "这里是选区前面", paragraph = "整段：满纸荒唐言，一把辛酸泪。")
        val msgs = Prompts.explainMessages("满纸荒唐言", ctx, "medium", "多讲历史背景")
        assertEquals(2, msgs.size)
        val user = msgs[1].content
        assertTrue(user.contains("《红楼梦》"))
        assertTrue(user.contains("曹雪芹"))
        assertTrue(user.contains("第一回"))
        assertTrue(user.contains("这里是选区前面"))
        assertTrue(user.contains("【选中的文字】\n满纸荒唐言"))
        assertTrue(user.contains("300 字"))
        assertTrue(msgs[0].content.contains("多讲历史背景"))
        assertTrue(msgs[0].content.contains("不要透露"))
        // 前文最多约 1500 字
        val pre = user.substringAfter("【前文（读到这里为止）】\n").substringBefore("\n")
        assertTrue(pre.length <= 1500)
    }

    @Test fun translateAndLookupPrompts() {
        val t = Prompts.translateMessages("Hello", "zh-CN")
        assertTrue(t[0].content.contains("简体中文"))
        assertEquals("Hello", t[1].content)
        val l = Prompts.lookupMessages("ephemeral", "Life is ephemeral.", "zh-CN")
        assertTrue(l[1].content.contains("词：ephemeral"))
        assertTrue(l[1].content.contains("所在句子：Life is ephemeral."))
        assertEquals(4, Prompts.REASKS.size)
        val f = Prompts.followUp(t, "  再说一遍 ")
        assertEquals("再说一遍", f.last().content)
        assertEquals("user", f.last().role)
    }

    @Test fun batchTranslationPromptAndParser() {
        val m = Prompts.translateBatchMessages(listOf("One", "Two"), "zh-CN")
        assertTrue(m[0].content.contains("<<<编号>>>"))
        assertTrue(m[1].content.contains("<<<1>>>\nOne"))
        assertTrue(m[1].content.contains("<<<2>>>\nTwo"))
        assertEquals(
            listOf("第一段", "第二段"),
            Prompts.parseBatchTranslations("<<<1>>>\n第一段\n\n<<<2>>>\n第二段", 2),
        )
        assertNull(Prompts.parseBatchTranslations("<<<1>>>\n只有一段", 2))
        assertNull(Prompts.parseBatchTranslations("<<<2>>>\n顺序不对\n<<<1>>>\n也不行", 2))
    }

    @Test fun sentenceTranslationPromptKeepsParagraphContextAndPerSentenceMarkers() {
        val m = Prompts.translateSentenceMessages(
            "Hello. World.",
            listOf("Hello.", "World."),
            "zh-CN",
        )
        assertTrue(m[0].content.contains("<<<编号>>>"))
        assertTrue(m[1].content.contains("Hello. World."))
        assertTrue(m[1].content.contains("不要翻译这一整段"))
        assertTrue(m[1].content.contains("<<<1>>>\nHello."))
        assertTrue(m[1].content.contains("<<<2>>>\nWorld."))
    }

    @Test fun singleSentencePromptHasNoMarkerProtocol() {
        // 单句段落（标题、引文落款等）不走编号标记协议——这是“标题/引文漏译”问题的根因修复：
        // 对一句话，模型经常不愿意按要求带 <<<1>>> 标记，所以这里干脆不要求它带。
        val m = Prompts.translateSingleSentenceMessages("Web Thinking: The Searchlight", "zh-CN")
        assertFalse(m[0].content.contains("<<<"))
        assertFalse(m[1].content.contains("<<<"))
        assertTrue(m[1].content.contains("Web Thinking: The Searchlight"))
        assertEquals("user", m[1].role)
    }
}

class SseParserTest {
    private fun line(content: String) = "data: {\"id\":\"1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":${MiniJson.quote(content)}},\"finish_reason\":null}]}"

    @Test fun normalStream() {
        val p = SseParser()
        val out = StringBuilder()
        val lines = listOf(": keep-alive", "", line("你"), "", line("好"), "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}", "data: [DONE]")
        var done = false
        for (l in lines) when (val c = p.feed(l)) {
            is AiChunk.Text -> out.append(c.text)
            AiChunk.Done -> done = true
            else -> {}
        }
        assertEquals("你好", out.toString())
        assertTrue(done)
        assertEquals(AiChunk.Done, p.close())
    }

    @Test fun interruptedMidway() {
        val p = SseParser()
        assertEquals(AiChunk.Text("半"), p.feed(line("半")))
        val end = p.close()
        assertTrue(end is AiChunk.Failed)
        assertTrue((end as AiChunk.Failed).partial)
        assertTrue(end.message.contains("断开"))
    }

    @Test fun emptyStreamFails() {
        val p = SseParser()
        assertNull(p.feed("data: {broken"))
        val end = p.close() as AiChunk.Failed
        assertFalse(end.partial)
    }

    @Test fun finishReasonWithoutDoneIsOk() {
        val p = SseParser()
        p.feed(line("A"))
        p.feed("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}")
        assertEquals(AiChunk.Done, p.close())
    }

    @Test fun errorInsideStream() {
        val p = SseParser()
        val c = p.feed("data: {\"error\":{\"message\":\"Insufficient balance\",\"code\":\"x\"}}")
        assertTrue(c is AiChunk.Failed)
        assertTrue((c as AiChunk.Failed).message.contains("余额"))
    }

    @Test fun crlfLines() {
        val p = SseParser()
        assertEquals(AiChunk.Text("x"), p.feed(line("x") + "\r"))
    }
}

class AiErrorsTest {
    @Test fun httpCodes() {
        assertTrue(AiErrors.fromHttp(401, "{\"error\":{\"message\":\"Invalid API key\"}}").contains("API Key 不对"))
        assertTrue(AiErrors.fromHttp(402, "").contains("额度"))
        assertTrue(AiErrors.fromHttp(429, "{\"error\":{\"message\":\"rate limit\"}}").contains("限流"))
        assertTrue(AiErrors.fromHttp(429, "{\"error\":{\"message\":\"You exceeded your current quota\"}}").contains("额度"))
        assertTrue(AiErrors.fromHttp(400, "{\"error\":{\"message\":\"Model does not exist\"}}").contains("模型名不对"))
        assertTrue(AiErrors.fromHttp(404, "<html>not found</html>").contains("接口地址不对"))
        assertTrue(AiErrors.fromHttp(503, "").contains("稍后再试"))
        assertTrue(AiErrors.fromHttp(400, "{\"error\":{\"message\":\"bad things\"}}").contains("bad things"))
    }

    @Test fun exceptions() {
        assertTrue(AiErrors.fromException(java.net.UnknownHostException("x")).contains("地址打不开"))
        assertTrue(AiErrors.fromException(java.net.SocketTimeoutException()).contains("超时"))
        assertTrue(AiErrors.fromException(java.net.ConnectException()).contains("地址打不开"))
        assertTrue(AiErrors.fromException(AiException("还没有填模型名")).contains("模型名"))
    }

    @Test fun modelsList() {
        val body = "{\"object\":\"list\",\"data\":[{\"id\":\"b-model\"},{\"id\":\"a-model\"},{\"id\":\"a-model\"}]}"
        assertEquals(listOf("a-model", "b-model"), AiClient.parseModels(body))
        assertEquals(emptyList<String>(), AiClient.parseModels("not json"))
    }
}

class AiCacheKeysTest {
    @Test fun keys() {
        val a = AiCacheKeys.of("translate", "Hello  world", "zh-CN", "m1")
        assertEquals(a, AiCacheKeys.of("translate", " Hello world ", "zh-CN", "m1"))
        assertNotEquals(a, AiCacheKeys.of("translate", "Hello world", "ja", "m1"))
        assertNotEquals(a, AiCacheKeys.of("translate", "Hello world", "zh-CN", "m2"))
        assertNotEquals(a, AiCacheKeys.of("lookup", "Hello world", "zh-CN", "m1"))
        assertEquals(64, a.length)
        // A6：不传提示词版本时默认 1，和显式传 1 结果完全一样（老缓存不会无故失效）；换个版本号就不命中
        assertEquals(a, AiCacheKeys.of("translate", "Hello  world", "zh-CN", "m1", 1))
        assertNotEquals(a, AiCacheKeys.of("translate", "Hello  world", "zh-CN", "m1", 2))
    }
}

class MiniJsonTest {
    @Test fun roundTrip() {
        val m = mapOf("a" to "x\"y\n中", "b" to listOf(1, 2.5, true, null), "c" to mapOf("d" to "e"))
        val s = MiniJson.write(m)
        val back = MiniJson.parse(s)
        assertEquals("x\"y\n中", MiniJson.path(back, "a"))
        assertEquals(2.5, MiniJson.path(back, "b", 1))
        assertEquals(1L, MiniJson.path(back, "b", 0))
        assertEquals("e", MiniJson.path(back, "c", "d"))
        assertEquals("\u4e2d", MiniJson.parse("\"\\u4e2d\""))
        assertNull(MiniJson.parseOrNull("{\"a\":"))
    }
}

class AiNetTest {
    @Test fun privateHosts() {
        assertTrue(AiNet.isPrivateHost("192.168.1.5"))
        assertTrue(AiNet.isPrivateHost("10.0.2.2"))
        assertTrue(AiNet.isPrivateHost("172.20.0.1"))
        assertTrue(AiNet.isPrivateHost("127.0.0.1"))
        assertTrue(AiNet.isPrivateHost("localhost"))
        assertFalse(AiNet.isPrivateHost("172.32.0.1"))
        assertFalse(AiNet.isPrivateHost("8.8.8.8"))
        assertFalse(AiNet.isPrivateHost("api.deepseek.com"))
    }

    @Test fun providerThinkingParametersAreMerged() {
        val c = AiClient(okhttp3.OkHttpClient())
        val off = c.requestBody(
            "deepseek-flash",
            listOf(ChatMessage("user", "hi")),
            true,
            thinkingBody = """{"thinking":{"type":"disabled"}}""",
        )
        assertEquals("disabled", MiniJson.path(MiniJson.parse(off), "thinking", "type"))

        val low = c.requestBody(
            "step-3.5-flash",
            listOf(ChatMessage("user", "hi")),
            true,
            thinkingBody = """{"reasoning_effort":"low"}""",
        )
        assertEquals("low", MiniJson.path(MiniJson.parse(low), "reasoning_effort"))

        val plain = c.requestBody("glm-4.7-flash", listOf(ChatMessage("user", "hi")), true)
        assertFalse(plain, plain.contains("reasoning_effort"))
        assertFalse(plain, plain.contains("thinking"))
    }

    @Test fun thinkingBodyCannotOverrideCoreRequestFields() {
        val c = AiClient(okhttp3.OkHttpClient())
        val body = c.requestBody(
            "mimo-v2.6-flash",
            listOf(ChatMessage("user", "实际消息")),
            false,
            thinkingBody = """{"model":"evil","messages":[],"stream":true,"temperature":0.1}""",
        )
        val json = MiniJson.parse(body)
        assertEquals("mimo-v2.6-flash", MiniJson.path(json, "model"))
        assertEquals(false, MiniJson.path(json, "stream"))
        assertEquals(0.1, MiniJson.path(json, "temperature"))
        assertEquals(1, MiniJson.arr(MiniJson.path(json, "messages"))?.size)
    }

    @Test fun thinkingBodyAcceptsCompactJsonAndRejectsInvalidInput() {
        assertEquals(
            "disabled",
            (AiThinkingBody.parse(""""thinking":{"type":"disabled"}""")["thinking"] as Map<*, *>)["type"],
        )
        assertEquals(
            "enabled",
            (AiThinkingBody.parse("""{"thinking":{"type":"enabled"}}""")["thinking"] as Map<*, *>)["type"],
        )
        assertTrue(AiThinkingBody.parse("   ").isEmpty())
        assertTrue(runCatching { AiThinkingBody.parse("not json") }.exceptionOrNull() is AiException)
    }

    @Test fun normalizeBase() {
        assertEquals("https://api.x.com/v1", AiNet.normalizeBase("https://api.x.com/v1/"))
        assertEquals("https://api.x.com/v1", AiNet.normalizeBase("https://api.x.com/v1/chat/completions"))
        assertEquals("https://api.x.com/v1", AiNet.normalizeBase("api.x.com/v1"))
        assertEquals("http://192.168.1.2:11434/v1", AiNet.normalizeBase("http://192.168.1.2:11434/v1"))
        val e = runCatching { AiNet.normalizeBase("http://api.x.com/v1") }.exceptionOrNull()
        assertTrue(e is AiException)
        assertTrue(runCatching { AiNet.normalizeBase("  ") }.exceptionOrNull() is AiException)
    }
}

/** A3：每本书的 AI 策略——纯逻辑，不依赖 Context/SharedPreferences（存取部分在 AiSettings，走设备真机验证） */
class BookAiPolicyTest {
    @Test fun followGlobalNeverBlocks() {
        assertFalse(BookAiPolicy.FOLLOW_GLOBAL.blocks(AiSource.CLOUD))
        assertFalse(BookAiPolicy.FOLLOW_GLOBAL.blocks(AiSource.LOCAL))
    }

    @Test fun localOnlyBlocksCloudOnly() {
        assertTrue(BookAiPolicy.LOCAL_ONLY.blocks(AiSource.CLOUD))
        assertFalse(BookAiPolicy.LOCAL_ONLY.blocks(AiSource.LOCAL))
    }

    @Test fun offBlocksEverything() {
        assertTrue(BookAiPolicy.OFF.blocks(AiSource.CLOUD))
        assertTrue(BookAiPolicy.OFF.blocks(AiSource.LOCAL))
    }

    @Test fun ofRoundTripsAndFallsBackToFollowGlobal() {
        for (p in BookAiPolicy.entries) assertEquals(p, BookAiPolicy.of(p.key))
        assertEquals(BookAiPolicy.FOLLOW_GLOBAL, BookAiPolicy.of(null))
        assertEquals(BookAiPolicy.FOLLOW_GLOBAL, BookAiPolicy.of("garbage"))
    }
}
