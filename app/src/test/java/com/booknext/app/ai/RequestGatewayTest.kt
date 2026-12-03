package com.booknext.app.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 一个可控的假生成器：按调用次数（第几次重试）取对应的「延迟 + 要发的 chunk 列表」 */
private class FakeGenerator(
    override val label: String = "fake",
    override val cacheTag: String = "fake/1",
    private val attempts: List<Pair<Long, List<AiChunk>>>,
) : TextGenerator {
    var callCount = 0
    val temperaturesSeen = ArrayList<Double?>()
    override fun stream(messages: List<ChatMessage>, maxTokens: Int?, temperature: Double?): Flow<AiChunk> = flow {
        val idx = callCount.coerceAtMost(attempts.size - 1)
        callCount++
        temperaturesSeen.add(temperature)
        val (delayMs, chunks) = attempts[idx]
        if (delayMs > 0) delay(delayMs)
        for (c in chunks) emit(c)
    }
}

/** A1：统一请求网关——纯逻辑（looksLikeTimeout）、记录（RequestLog）、包装行为（GatewayGenerator） */
class RequestGatewayTest {
    @Before fun reset() {
        RequestLog.clear()
    }

    // ── looksLikeTimeout：只有这几类才值得自动重试 ──
    @Test fun looksLikeTimeoutMatchesKnownPatterns() {
        assertTrue(looksLikeTimeout("请求超时，请稍后再试"))
        assertTrue(looksLikeTimeout("Connection timeout"))
        assertTrue(looksLikeTimeout("连接中途断开了，上面是已经收到的部分"))
        assertTrue(looksLikeTimeout("地址打不开：连接被拒绝"))
        assertFalse(looksLikeTimeout("API Key 不对或已失效，请检查后重新粘贴"))
        assertFalse(looksLikeTimeout("余额或免费额度用完了"))
        assertFalse(looksLikeTimeout(""))
    }

    // ── RequestLog：记录的基本生命周期 ──
    @Test fun requestLogRecordsLifecycle() {
        val r = RequestLog.start("explain", "book1", "硅基流动 · Qwen", "siliconflow/qwen")
        assertNull(r.finishedAt)
        assertNull(r.outcome)
        RequestLog.finish(r, "done", gotText = true)
        assertNotNull(r.finishedAt)
        assertEquals("done", r.outcome)
        assertTrue(r.gotText)
        assertTrue(r.durationMs!! >= 0)
        assertEquals(listOf(r), RequestLog.recent(1))
    }

    @Test fun requestLogRingBufferTrimsAtCapacity() {
        // nextId 是跨用例共享的全局自增计数器，clear() 只清空缓冲区不重置它，
        // 所以这里只验证相对不变量（容量封顶、严格递增、recent(1) 就是最后一条），不断言绝对 id 值。
        repeat(210) { RequestLog.start("ask_book", "", "fake", "fake/1") }
        val all = RequestLog.recent(1000)
        assertEquals(200, all.size) // 容量 200：只留最新的，更早的被挤掉
        assertEquals(all.map { it.id }, all.map { it.id }.sorted())
        assertEquals(all.last(), RequestLog.recent(1).first())
    }

    // ── GatewayGenerator：成功、不需要重试，不该多出 Stalled ──
    @Test fun gatewayForwardsSuccessWithoutStall() = runBlocking {
        val fake = FakeGenerator(attempts = listOf(0L to listOf(AiChunk.Text("你好"), AiChunk.Done)))
        val gw = GatewayGenerator(fake, feature = "explain", bookKey = "book1", firstChunkTimeoutMs = 1000)
        val out = gw.stream(listOf(ChatMessage("user", "问"))).toList()
        assertEquals(listOf(AiChunk.Text("你好"), AiChunk.Done), out)
        assertEquals(1, fake.callCount)
        val rec = RequestLog.recent(1).first()
        assertEquals("explain", rec.feature)
        assertEquals("book1", rec.bookKey)
        assertEquals("done", rec.outcome)
        assertTrue(rec.gotText)
    }

    // ── 首字慢但最终还是成功：应该先看到 Stalled，再看到正常内容 ──
    @Test fun gatewayEmitsStalledThenDeliversLateSuccess() = runBlocking {
        // 超时设得很短、假生成器延迟设得很长，中间留足余量，避免 CI 环境偶尔卡顿造成的计时抢跑
        val fake = FakeGenerator(attempts = listOf(300L to listOf(AiChunk.Text("迟到的回答"), AiChunk.Done)))
        val gw = GatewayGenerator(fake, feature = "ask_book", bookKey = "book1", firstChunkTimeoutMs = 15)
        val out = gw.stream(listOf(ChatMessage("user", "问"))).toList()
        assertEquals(
            listOf(AiChunk.Stalled(15), AiChunk.Text("迟到的回答"), AiChunk.Done),
            out,
        )
        assertEquals(1, fake.callCount) // 慢不等于失败，不触发重试
        assertEquals("done", RequestLog.recent(1).first().outcome)
    }

    // ── 核心场景（自检时发现的 bug）：第一次完全没出字就超时失败，自动重试一次且重试成功——
    //    外面只应该看到第二次（成功）的结果，绝对不能看到第一次那个 Failed，否则调用点那套
    //    「收到 Failed 就记下来，最后据此判定成败」的既有写法会把重试成功误判成失败。 ──
    @Test fun gatewayRetriesOnceOnTimeoutAndHidesFirstFailureWhenRetrySucceeds() = runBlocking {
        val fake = FakeGenerator(
            attempts = listOf(
                0L to listOf(AiChunk.Failed("请求超时，请稍后再试", false)),
                0L to listOf(AiChunk.Text("重试后的正确答案"), AiChunk.Done),
            ),
        )
        val gw = GatewayGenerator(fake, feature = "ask_book", bookKey = "book1", firstChunkTimeoutMs = 1000)
        val out = gw.stream(listOf(ChatMessage("user", "问"))).toList()
        // 外面完全看不到第一次的 Failed，只看到第二次的 Text/Done
        assertEquals(listOf(AiChunk.Text("重试后的正确答案"), AiChunk.Done), out)
        assertEquals(2, fake.callCount)
        // 两条记录都留痕：第一条是 retried_timeout，第二条是 done
        val recs = RequestLog.recent(2)
        assertEquals("retried_timeout", recs[0].outcome)
        assertEquals("done", recs[1].outcome)
    }

    // ── 重试只做一次：两次都失败就正常报错，不会无限重试 ──
    @Test fun gatewayRetriesAtMostOnce() = runBlocking {
        val fake = FakeGenerator(
            attempts = listOf(
                0L to listOf(AiChunk.Failed("连接中途断开了，上面是已经收到的部分", true)),
                0L to listOf(AiChunk.Failed("请求超时，请稍后再试", false)),
                0L to listOf(AiChunk.Text("不该走到这里"), AiChunk.Done),
            ),
        )
        val gw = GatewayGenerator(fake, feature = "ask_book", bookKey = "", firstChunkTimeoutMs = 1000)
        val out = gw.stream(listOf(ChatMessage("user", "问"))).toList()
        assertEquals(listOf(AiChunk.Failed("请求超时，请稍后再试", false)), out)
        assertEquals(2, fake.callCount) // 只重试了一次，没有第三次
        assertEquals("failed", RequestLog.recent(1).first().outcome)
    }

    // ── 不是超时类错误（例如 Key 不对）：不重试，原样报错 ──
    @Test fun gatewayDoesNotRetryNonTimeoutFailure() = runBlocking {
        val fake = FakeGenerator(attempts = listOf(0L to listOf(AiChunk.Failed("API Key 不对或已失效，请检查后重新粘贴", false))))
        val gw = GatewayGenerator(fake, feature = "translate", bookKey = "", firstChunkTimeoutMs = 1000)
        val out = gw.stream(listOf(ChatMessage("user", "问"))).toList()
        assertEquals(listOf(AiChunk.Failed("API Key 不对或已失效，请检查后重新粘贴", false)), out)
        assertEquals(1, fake.callCount)
    }

    // ── 已经出过字再失败（哪怕消息像断线）：不重试，避免把已经吐出来的内容再发一遍 ──
    @Test fun gatewayDoesNotRetryWhenSomeTextAlreadyArrived() = runBlocking {
        val fake = FakeGenerator(
            attempts = listOf(
                0L to listOf(AiChunk.Text("半"), AiChunk.Failed("连接中途断开了，上面是已经收到的部分", true)),
            ),
        )
        val gw = GatewayGenerator(fake, feature = "explain", bookKey = "", firstChunkTimeoutMs = 1000)
        val out = gw.stream(listOf(ChatMessage("user", "问"))).toList()
        assertEquals(listOf(AiChunk.Text("半"), AiChunk.Failed("连接中途断开了，上面是已经收到的部分", true)), out)
        assertEquals(1, fake.callCount)
        val rec = RequestLog.recent(1).first()
        assertEquals("failed", rec.outcome)
        assertTrue(rec.gotText)
    }

    // ── B3：网关原样透传 temperature，不吞也不替换 ──
    @Test fun gatewayPassesThroughTemperatureUnchanged() = runBlocking {
        val fake = FakeGenerator(attempts = listOf(0L to listOf(AiChunk.Text("好"), AiChunk.Done)))
        val gw = GatewayGenerator(fake, feature = "chapter_extract", bookKey = "book1", firstChunkTimeoutMs = 1000)
        gw.stream(listOf(ChatMessage("user", "问")), temperature = 0.2).toList()
        assertEquals(listOf(0.2), fake.temperaturesSeen)
        gw.stream(listOf(ChatMessage("user", "问"))).toList()
        assertEquals(listOf(0.2, null), fake.temperaturesSeen) // 不传就是 null，不会被网关偷偷填一个值
    }
}
