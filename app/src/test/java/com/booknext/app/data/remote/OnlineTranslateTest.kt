package com.booknext.app.data.remote

import com.booknext.app.ui.reader.BookTabs
import com.booknext.app.ui.settings.SpeedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 在线翻译（11-27 加微软翻译）的纯逻辑：必应网页参数和结果解析、语言代码、切段、两家之间的回退，以及卡片页签字号 */
class OnlineTranslateTest {

    // 和 2026-11-27 实测的必应翻译页同样格式的片段（值是编的）
    private val page = """
        <html><head><script>var _G={ST:(new Date),IG:"0A1B2C3D4E5F60718293A4B5C6D7E8F9",EP:{}};</script></head>
        <body><div id="rich_tta" data-iid="translator.5025"></div>
        <script>var params_AbusePreventionHelper = [1764219999000,"tok-ABCdef_123",3600000];</script></body></html>
    """.trimIndent()

    // ── 取参数 ──
    @Test fun parsesParamsFromPage() {
        val p = BingWeb.parseParams("cn.bing.com", page, now = 1000L)
        assertNotNull(p)
        p!!
        assertEquals("cn.bing.com", p.host)
        assertEquals("0A1B2C3D4E5F60718293A4B5C6D7E8F9", p.ig)
        assertEquals("translator.5025", p.iid)
        assertEquals("1764219999000", p.key)
        assertEquals("tok-ABCdef_123", p.token)
        assertEquals(3600000L, p.ttlMs)
        assertEquals(1000L, p.fetchedAt)
    }

    @Test fun pageFormatChangedGivesNull() {
        assertNull(BingWeb.parseParams("cn.bing.com", "<html>没有参数</html>", 0))
        assertNull(BingWeb.parseParams("cn.bing.com", page.replace("IG:\"", "XX:\""), 0))                    // 没有 IG
        assertNull(BingWeb.parseParams("cn.bing.com", page.replace("params_AbusePreventionHelper", "x"), 0))  // 没有 token
        assertNull(BingWeb.parseParams("cn.bing.com", "", 0))
    }

    @Test fun missingIidUsesDefault() {
        val p = BingWeb.parseParams("www.bing.com", page.replace("data-iid=\"translator.5025\"", ""), 0)
        assertEquals("translator.5028", p!!.iid)
    }

    @Test fun paramsExpire() {
        val p = BingWeb.parseParams("cn.bing.com", page, now = 0)!!
        assertTrue(BingWeb.isFresh(p, 10 * 60 * 1000L))                 // 10 分钟：还能用
        assertFalse(BingWeb.isFresh(p, 50 * 60 * 1000L))                // 到 50 分钟就换新的（比页面给的 1 小时早）
        assertFalse(BingWeb.isFresh(p.copy(ttlMs = 60_000), 61_000))    // 页面给的有效期更短时按页面的
        assertFalse(BingWeb.isFresh(p.copy(fetchedAt = 5_000), 1_000))  // 时间倒退（改了系统时间）也算过期
        assertTrue(BingWeb.isFresh(p, 0))
    }

    // ── 语言代码 ──
    @Test fun langCodes() {
        assertEquals("zh-Hans", BingWeb.langCode("zh-CN"))
        assertEquals("zh-Hant", BingWeb.langCode("zh-TW"))
        assertEquals("zh-Hans", BingWeb.langCode("zh"))
        assertEquals("en", BingWeb.langCode("en"))
        assertEquals("ja", BingWeb.langCode(" ja "))
        assertEquals("auto-detect", BingWeb.langCode("auto"))
        assertEquals("auto-detect", BingWeb.langCode(""))
    }

    // ── 解析结果 ──
    @Test fun parsesTranslation() {
        val body = """[{"translations":[{"text":"对威廉姆斯所描述的情况的常用类比是彩票。","to":"zh-Hans"}],"usedLLM":true,"detectedLanguage":{"language":"en"}}]"""
        val r = BingWeb.parseResult(body)
        assertTrue(r is BingWeb.Result.Ok)
        r as BingWeb.Result.Ok
        assertEquals("对威廉姆斯所描述的情况的常用类比是彩票。", r.text)
        assertEquals("en", r.detected)
    }

    @Test fun emptyOrBrokenBodyIsRetryableError() {
        for (b in listOf(null, "", "   ", "<html>出错了</html>", "[{\"translations\":")) {
            val r = BingWeb.parseResult(b)
            assertTrue("应当是失败：$b", r is BingWeb.Result.Err)
            assertTrue((r as BingWeb.Result.Err).retry)
        }
    }

    @Test fun errorObjects() {
        val stale = BingWeb.parseResult("""{"statusCode":205}""") as BingWeb.Result.Err
        assertEquals(205, stale.code); assertTrue(stale.retry)            // 参数过期：重新取参数再试
        val busy = BingWeb.parseResult("""{"statusCode":429}""") as BingWeb.Result.Err
        assertEquals(429, busy.code); assertFalse(busy.retry)              // 太频繁：再试也没用
        val captcha = BingWeb.parseResult("""{"ShowCaptcha":true}""") as BingWeb.Result.Err
        assertFalse(captcha.retry)
        val other = BingWeb.parseResult("""{"statusCode":500,"errorMessage":"内部错误"}""") as BingWeb.Result.Err
        assertEquals("内部错误", other.message)
    }

    @Test fun noTranslationInArray() {
        assertTrue(BingWeb.parseResult("[]") is BingWeb.Result.Err)
        assertTrue(BingWeb.parseResult("""[{"translations":[]}]""") is BingWeb.Result.Err)
        assertTrue(BingWeb.parseResult("""[{"translations":[{"text":""}]}]""") is BingWeb.Result.Err)
    }

    // ── 切段 ──
    @Test fun shortTextIsOnePart() {
        assertEquals(listOf("Hello."), BingWeb.splitText("Hello.", 1000))
        assertTrue(BingWeb.splitText("", 1000).isEmpty())
    }

    @Test fun longTextSplitsAtSentenceEnds() {
        val sentence = "这是一句用来测试切段的话，长度大约二十个字。"
        val text = sentence.repeat(120)   // 约 2600 字
        val parts = BingWeb.splitText(text, 1000)
        assertTrue(parts.size >= 3)
        assertEquals(text, parts.joinToString(""))           // 拼回去和原文一样
        assertTrue(parts.all { it.length <= 1000 })
        assertTrue(parts.dropLast(1).all { it.endsWith("。") })   // 都在句号处切
    }

    @Test fun noPunctuationHardCut() {
        val text = "a".repeat(2500)
        val parts = BingWeb.splitText(text, 1000)
        assertEquals(listOf(1000, 1000, 500), parts.map { it.length })
        assertEquals(text, parts.joinToString(""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun badMaxThrows() { BingWeb.splitText("abc", 0) }

    // ── 两家之间的先后和说明 ──
    @Test fun orderPutsPreferredFirst() {
        assertEquals(listOf(OnlineService.MICROSOFT, OnlineService.GOOGLE), OnlineOrder.order(OnlineService.MICROSOFT))
        assertEquals(listOf(OnlineService.GOOGLE, OnlineService.MICROSOFT), OnlineOrder.order(OnlineService.GOOGLE))
    }

    @Test fun defaultServiceIsMicrosoft() {
        assertEquals(OnlineService.MICROSOFT, OnlineService.of(null))
        assertEquals(OnlineService.MICROSOFT, OnlineService.of("nope"))
        assertEquals(OnlineService.GOOGLE, OnlineService.of("google"))
    }

    @Test fun notes() {
        assertNull(OnlineOrder.note(OnlineService.MICROSOFT, OnlineService.MICROSOFT, null))
        assertEquals("微软翻译不可用（连接超时），已用谷歌翻译", OnlineOrder.note(OnlineService.MICROSOFT, OnlineService.GOOGLE, "连接超时"))
        assertEquals("谷歌翻译不可用，已用微软翻译", OnlineOrder.note(OnlineService.GOOGLE, OnlineService.MICROSOFT, null))
        assertEquals("谷歌翻译不可用，已用微软翻译", OnlineOrder.note(OnlineService.GOOGLE, OnlineService.MICROSOFT, " "))
    }

    @Test fun bothFailedMessage() {
        assertEquals("在线翻译失败", OnlineOrder.bothFailed(emptyList()))
        assertEquals("在线翻译失败：微软翻译：超时；谷歌翻译：连不上 Google（国内要开代理）",
            OnlineOrder.bothFailed(listOf(OnlineService.MICROSOFT to "超时", OnlineService.GOOGLE to "连不上 Google（国内要开代理）")))
    }

    // ── AI 读书页签字号、测速显示 ──
    @Test fun tabFontFits() {
        // 宽 380dp、4 个页签、最长 4 个字、字体正常：放得下 14sp
        assertEquals(14f, BookTabs.fontSizeSp(380f, 4, 4, 1.0f), 0.01f)
        // 系统字体调大到 1.3 倍：缩小到能放下
        val big = BookTabs.fontSizeSp(380f, 4, 4, 1.3f)
        assertTrue(big < 14f && big >= 10f)
        assertTrue((380f / 4 - 32f) >= big * 4 * 1.3f - 0.01f)
        // 太窄时最小 10sp；数量为 0 时给默认值
        assertEquals(10f, BookTabs.fontSizeSp(200f, 4, 4, 1.5f), 0.01f)
        assertEquals(14f, BookTabs.fontSizeSp(380f, 0, 4, 1f), 0.01f)
    }

    @Test fun speedText() {
        assertEquals("850 毫秒", SpeedText.format(850))
        assertEquals("1.0 秒", SpeedText.format(1000))
        assertEquals("3.3 秒", SpeedText.format(3340))
    }
}
