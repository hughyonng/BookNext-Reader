package com.booknext.app.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 离线翻译（第 3 轮第 7 项）的纯逻辑：下载续传与换源、空间与内存判断、提示词、引擎顺序、模型清单 */
class OfflineTest {

    // ── 下载 ──
    @Test fun resumeFromPartOrRestart() {
        assertEquals(0L, DownloadMath.resumeOffset(0, 100))
        assertEquals(40L, DownloadMath.resumeOffset(40, 100))
        assertEquals(100L, DownloadMath.resumeOffset(100, 100))
        assertEquals(0L, DownloadMath.resumeOffset(150, 100))   // 比总大小还大：坏了，从头来
        assertEquals(0L, DownloadMath.resumeOffset(-1, 100))
    }

    @Test fun rangeHeaderOnlyWhenResuming() {
        assertNull(DownloadMath.rangeHeader(0))
        assertEquals("bytes=1024-", DownloadMath.rangeHeader(1024))
    }

    @Test fun replyClassification() {
        assertEquals(DownloadMath.Reply.APPEND, DownloadMath.classify(206, 500))
        assertEquals(DownloadMath.Reply.APPEND, DownloadMath.classify(200, 0))
        assertEquals(DownloadMath.Reply.RESTART, DownloadMath.classify(200, 500))   // 服务器不支持续传
        assertEquals(DownloadMath.Reply.DONE, DownloadMath.classify(416, 500))
        assertEquals(DownloadMath.Reply.FAIL, DownloadMath.classify(416, 0))
        assertEquals(DownloadMath.Reply.FAIL, DownloadMath.classify(404, 0))
        assertEquals(DownloadMath.Reply.FAIL, DownloadMath.classify(503, 100))
    }

    @Test fun sourceFallbackOrder() {
        assertEquals(1, DownloadMath.nextSource(2, 0))   // 魔搭失败 → Hugging Face
        assertNull(DownloadMath.nextSource(2, 1))        // 都试过了
        assertNull(DownloadMath.nextSource(1, 0))
    }

    @Test fun progressAndEta() {
        assertEquals(0f, DownloadMath.fraction(10, 0))
        assertEquals(0.5f, DownloadMath.fraction(50, 100))
        assertEquals(1f, DownloadMath.fraction(200, 100))
        assertNull(DownloadMath.etaText(1000, 10.0))                       // 速度太慢不显示
        assertEquals("不到 1 分钟", DownloadMath.etaText(1024L * 1024 * 10, 1024.0 * 1024))
        assertEquals("约 2 分钟", DownloadMath.etaText(1024L * 1024 * 90, 1024.0 * 1024))
        assertEquals("100 MB / 440 MB", DownloadMath.sizeLine(100L * 1024 * 1024, 440L * 1024 * 1024))
    }

    // ── 提示词 ──
    @Test fun chinesePromptForChineseTarget() {
        val p = HyMtPrompt.userMessage("Hello world", "zh-CN", sourceIsChinese = false)
        assertTrue(p.startsWith("将以下文本翻译为中文"))
        assertTrue(p.endsWith("Hello world"))
    }

    @Test fun englishPromptForForeignToForeign() {
        val p = HyMtPrompt.userMessage("Bonjour", "ja", sourceIsChinese = false)
        assertTrue(p.startsWith("Translate the following text into Japanese"))
    }

    @Test fun chineseSourceUsesChineseLangNames() {
        assertTrue(HyMtPrompt.userMessage("你好", "en", sourceIsChinese = true).startsWith("将以下文本翻译为英语"))
    }

    @Test fun fullPromptHasChatMarks() {
        val p = HyMtPrompt.fullPrompt("hi", "zh-CN", false)
        assertTrue(p.startsWith("<｜hy_begin▁of▁sentence｜><｜hy_User｜>"))
        assertTrue(p.endsWith("<｜hy_Assistant｜>"))
    }

    @Test fun cleanStripsSpecialTokens() {
        assertEquals("你好", HyMtPrompt.clean("  你好<｜hy_place▁holder▁no▁2｜>\n"))
    }

    @Test fun splitLongText() {
        assertEquals(emptyList<String>(), HyMtPrompt.split("   "))
        assertEquals(listOf("短句"), HyMtPrompt.split("短句"))
        val long = (1..40).joinToString("") { "这是第${it}句话，内容比较长一点。" }
        val parts = HyMtPrompt.split(long, maxChars = 100)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 100 })
        assertEquals(long.replace("\n", ""), parts.joinToString(""))     // 不丢字
        assertTrue(parts.dropLast(1).all { it.endsWith("。") })           // 在句末断开
    }

    @Test fun splitWithoutPunctuationHardCuts() {
        val s = "a".repeat(250)
        val parts = HyMtPrompt.split(s, maxChars = 100)
        assertEquals(listOf(100, 100, 50), parts.map { it.length })
    }

    @Test fun maxTokensBounded() {
        assertEquals(64, HyMtPrompt.maxTokensFor(""))
        assertEquals(1536, HyMtPrompt.maxTokensFor("x".repeat(5000)))
    }

    @Test fun supportedTargets() {
        assertTrue(HyMtPrompt.supports("zh-CN")); assertTrue(HyMtPrompt.supports("ru"))
        assertFalse(HyMtPrompt.supports("xx"))
    }

    // ── 引擎顺序（11-27：最后兜底的「谷歌翻译」改成「在线翻译」，里面再按设置先微软后谷歌） ──
    @Test fun defaultOrderAiOfflineOnline() {
        assertEquals(listOf(TrEngine.AI, TrEngine.OFFLINE, TrEngine.ONLINE),
            TranslateRouter.order(TrEngine.AI, preferOffline = false, aiUsable = true, offlineReady = true))
    }

    @Test fun preferOfflineFirst() {
        assertEquals(listOf(TrEngine.OFFLINE, TrEngine.AI, TrEngine.ONLINE),
            TranslateRouter.order(TrEngine.AI, preferOffline = true, aiUsable = true, offlineReady = true))
    }

    @Test fun skipsUnavailableAndOnlineAlwaysLast() {
        assertEquals(listOf(TrEngine.OFFLINE, TrEngine.ONLINE), TranslateRouter.order(TrEngine.AI, false, aiUsable = false, offlineReady = true))
        assertEquals(listOf(TrEngine.ONLINE), TranslateRouter.order(TrEngine.AI, false, aiUsable = false, offlineReady = false))
        assertEquals(listOf(TrEngine.AI, TrEngine.ONLINE), TranslateRouter.order(TrEngine.OFFLINE, false, aiUsable = true, offlineReady = false))
    }

    @Test fun chosenEngineGoesFirst() {
        assertEquals(listOf(TrEngine.OFFLINE, TrEngine.AI, TrEngine.ONLINE), TranslateRouter.order(TrEngine.OFFLINE, false, true, true))
        assertEquals(listOf(TrEngine.ONLINE), TranslateRouter.order(TrEngine.ONLINE, true, true, true))   // 选在线翻译就只用在线翻译
    }

    @Test fun fallbackNotes() {
        assertNull(TranslateRouter.note(TrEngine.AI, TrEngine.AI, null))
        assertEquals("AI 助手未连接，已用在线翻译", TranslateRouter.note(TrEngine.AI, TrEngine.ONLINE, null))
        assertEquals("AI 助手未连接，已用微软翻译", TranslateRouter.note(TrEngine.AI, TrEngine.ONLINE, null, "微软翻译"))
        assertEquals("AI 助手出错（超时），已用离线翻译", TranslateRouter.note(TrEngine.AI, TrEngine.OFFLINE, "AI 助手出错（超时）"))
        assertEquals("还没有下载离线翻译模型，已用谷歌翻译", TranslateRouter.note(TrEngine.OFFLINE, TrEngine.ONLINE, null, "谷歌翻译"))
        assertNull(TranslateRouter.note(TrEngine.ONLINE, TrEngine.ONLINE, null, "微软翻译"))
        assertEquals(TrEngine.AI, TrEngine.of("nope")); assertEquals(TrEngine.OFFLINE, TrEngine.of("offline"))
        assertEquals(TrEngine.AI, TrEngine.of(null))
    }

    @Test fun oldGoogleKeyMeansOnline() {
        // 旧版本面板里选「谷歌翻译」存的是 google：升级后当成在线翻译
        assertEquals(TrEngine.ONLINE, TrEngine.of("google"))
        assertEquals(TrEngine.ONLINE, TrEngine.of("online"))
    }

    // ── CPU 检测 ──
    @Test fun cpuDetection() {
        val gen2 = "processor\t: 0\nBogoMIPS\t: 38.40\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm lrcpc dcpop asimddp asimdfhm i8mm bf16\n"
        assertTrue(LlamaNative.cpuSupported("arm64-v8a", gen2))
        assertFalse(LlamaNative.cpuSupported("arm64-v8a", "Features\t: fp asimd evtstrm aes asimddp asimdhp\n"))   // 缺 i8mm
        assertFalse(LlamaNative.cpuSupported("arm64-v8a", "Features\t: fp asimd evtstrm aes crc32\n"))
        assertFalse(LlamaNative.cpuSupported("arm64-v8a", ""))
        assertFalse(LlamaNative.cpuSupported("arm64-v8a", "Features\t: fp asimd xi8mm asimddp asimdhp\n"))   // 整词匹配，不认 xi8mm
        assertTrue(LlamaNative.cpuSupported("x86_64", ""))
        assertFalse(LlamaNative.cpuSupported("armeabi-v7a", "Features: asimddp i8mm asimdhp"))
    }

    // ── 模型清单 ──
    @Test fun catalogIsConsistent() {
        assertEquals(OfflineModels.ALL.size, OfflineModels.ALL.map { it.id }.toSet().size)
        OfflineModels.ALL.forEach { m ->
            assertTrue(m.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(m.sizeBytes > 1024L * 1024 * 1024)
            assertTrue(m.sources.isNotEmpty() && m.sources.all { it.url.startsWith("https://") && it.url.endsWith(m.fileName) })
            assertEquals("魔搭社区", m.sources.first().name)                 // 优先魔搭
            assertEquals(4096, m.contextTokens)                               // 官方上限 8192，手机上用 4096
            assertTrue(OfflineModels.usable(m))
        }
        assertEquals(OfflineModels.ACCURATE, OfflineModels.ALL.first())                    // 默认推荐更准确版
        assertEquals(OfflineModels.ACCURATE, OfflineModels.chosen(null))
        assertEquals(OfflineModels.STANDARD, OfflineModels.chosen("hymt3-1.8b-q4km"))
        assertEquals(OfflineModels.ACCURATE, OfflineModels.chosen("hymt2-1.8b-1.25bit"))   // 旧的二代 id：退回默认
        assertEquals("约 1.3 GB", OfflineModels.STANDARD.sizeText)
        assertEquals("约 1.8 GB", OfflineModels.ACCURATE.sizeText)
        assertEquals("约 200 MB", OfflineModel.gbText(200L * 1024 * 1024))
    }

    @Test fun memoryCheck() {
        val gb = 1024L * 1024 * 1024
        assertTrue(OfflineModels.memoryEnough(3 * gb, OfflineModels.ACCURATE))
        assertFalse(OfflineModels.memoryEnough(2 * gb, OfflineModels.ACCURATE))   // 更准确版要 2 GB 以上
        assertTrue(OfflineModels.memoryEnough(2 * gb, OfflineModels.STANDARD))
        assertFalse(OfflineModels.memoryEnough(1 * gb, OfflineModels.STANDARD))
    }

    @Test fun spaceCheckCountsAlreadyDownloadedPart() {
        val m = OfflineModels.STANDARD
        assertFalse(OfflineModels.spaceEnough(m.sizeBytes, m, 0))                  // 正好等于文件大小还不够（要留余量）
        assertTrue(OfflineModels.spaceEnough(m.needSpaceBytes, m, 0))
        assertTrue(OfflineModels.spaceEnough(OfflineModel.SPACE_MARGIN + 10, m, m.sizeBytes))   // 已经下完，只要余量
        assertTrue(OfflineModels.spaceEnough(m.needSpaceBytes, m, -5))              // 异常的已下大小按 0 算
    }

    /** 安装包里编进去的 llama.cpp 版本必须和 Actions 拉取的 .github/llama-cpp.ref 一致 */
    @Test fun builtLlamaRefMatchesWorkflowFile() {
        val f = listOf(File("../.github/llama-cpp.ref"), File(".github/llama-cpp.ref")).firstOrNull { it.exists() } ?: return
        val kv = f.readLines().mapNotNull { l -> l.trim().takeIf { !it.startsWith("#") && it.contains('=') }?.split('=', limit = 2) }.associate { it[0] to it[1] }
        assertEquals(OfflineModels.BUILT_LLAMA_REF, "${kv["repo"]}@${kv["ref"]}")
    }
}
