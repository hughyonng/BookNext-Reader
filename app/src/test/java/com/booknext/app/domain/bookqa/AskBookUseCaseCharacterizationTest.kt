package com.booknext.app.domain.bookqa

import com.booknext.app.ai.AiCache
import com.booknext.app.ai.AiCacheDao
import com.booknext.app.ai.AiCacheEntity
import com.booknext.app.ai.AiChunk
import com.booknext.app.ai.AiCorpus
import com.booknext.app.ai.AiSource
import com.booknext.app.ai.BookChapter
import com.booknext.app.ai.BookAiPolicy
import com.booknext.app.ai.ChatMessage
import com.booknext.app.ai.Passage
import com.booknext.app.ai.ReadPos
import com.booknext.app.ai.ReadPrompts
import com.booknext.app.ai.TextGenerator
import com.booknext.app.ai.access.AiAccessGate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskBookUseCaseCharacterizationTest {
    @Test
    fun askStreamsTextAndBuildsTheSameCitationShape() = runBlocking {
        val material = AskMaterial(
            messages = listOf(
                ChatMessage("system", "固定系统提示"),
                ChatMessage("user", "【原文摘录】\n[1]（第一章）第一段原文\n[2]（第一章）第二段原文\n【问题】固定用户问题"),
            ),
            excerpts = listOf(
                Passage(1, 0, "第一章", 0, "第一段原文", 100),
                Passage(2, 0, "第一章", 20, "第二段原文", 100),
            ),
            overviewInsufficient = false,
        )
        val source = FakeMaterialSource(material)
        val generator = FakeGenerator(listOf("答案", "[1]"))
        val useCase = AskBookUseCase(source, FakeBackgroundSource(), AiCache(FakeCacheDao()), AiAccessGate())

        val events = mutableListOf<AskBookEvent>()
        useCase.execute(
            request(
                generator = generator,
                question = "固定用户问题",
            ),
        ).collect(events::add)

        assertEquals(listOf("固定系统提示", "【原文摘录】\n[1]（第一章）第一段原文\n[2]（第一章）第二段原文\n【问题】固定用户问题"), generator.received.last().map { it.content })
        assertEquals("答案[1]", (events.last() as AskBookEvent.Completed).result.answer)
        assertEquals(1, (events.last() as AskBookEvent.Completed).result.citations.size)
        assertFalse((events.last() as AskBookEvent.Completed).result.citesAreRefs)
        assertEquals(2, events.filterIsInstance<AskBookEvent.TextDelta>().size)
    }

    @Test
    fun noCitationForUnsentExcerptOrSupplement() {
        val material = AskMaterial(
            messages = listOf(ChatMessage("user", "【原文摘录】\\n[1]（第一章）甲乙")),
            excerpts = listOf(Passage(1, 0, "第一章", 0, "甲乙", 10), Passage(2, 0, "第一章", 2, "丙丁", 10)),
            overviewInsufficient = true, allowModelSupplement = true,
        )
        val req = request(generator = FakeGenerator(emptyList()), question = "依据是什么？")
        val result = AskBookUseCase.askResult(req, material, "【来自知识库】丙丁[2]【来自通用模型补充（非知识库）】甲乙[1]")
        assertTrue(result.citations.isEmpty())
        assertFalse(result.answer.contains("[2]"))
    }

    @Test
    fun toolCacheHitSkipsTheSecondGeneratorCall() = runBlocking {
        val material = ToolMaterial(
            messages = listOf(ChatMessage("user", "固定工具提示")),
            scope = "读到第一章为止",
            cacheKeyPart = "chapter-1",
        )
        val source = FakeMaterialSource(askMaterial = null, toolMaterial = material)
        val generator = FakeGenerator(listOf("工具答案"))
        val useCase = AskBookUseCase(source, FakeBackgroundSource(), AiCache(FakeCacheDao()), AiAccessGate())
        val request = request(
            generator = generator,
            tool = ReadPrompts.Tool.RECAP,
        )

        useCase.execute(request).collect {}
        useCase.execute(request).collect {}

        assertEquals(1, generator.calls)
    }

    @Test
    fun accessGateStopsDisabledBookBeforeAnyGeneratorCall() = runBlocking {
        val material = AskMaterial(
            messages = listOf(ChatMessage("user", "不应发送")),
            excerpts = emptyList(),
            overviewInsufficient = false,
        )
        val generator = FakeGenerator(listOf("不应生成"))
        val useCase = AskBookUseCase(
            FakeMaterialSource(material),
            FakeBackgroundSource(),
            AiCache(FakeCacheDao()),
            AiAccessGate(),
        )
        val events = mutableListOf<AskBookEvent>()

        useCase.execute(
            request(generator = generator).copy(bookPolicy = BookAiPolicy.OFF),
        ).collect(events::add)

        assertEquals(0, generator.calls)
        assertTrue(events.single() is AskBookEvent.Failed)
    }

    @Test
    fun backgroundKnowledgeUsesMaterialSourceWithoutReaderSnapshot() = runBlocking {
        val material = AskMaterial(
            messages = listOf(ChatMessage("user", "后台知识材料")),
            excerpts = emptyList(),
            overviewInsufficient = false,
            scope = "后台知识库 · 已读至第1章",
        )
        val background = FakeBackgroundSource(material)
        val generator = FakeGenerator(listOf("后台答案"))
        val useCase = AskBookUseCase(
            FakeMaterialSource(),
            background,
            AiCache(FakeCacheDao()),
            AiAccessGate(),
        )
        val events = mutableListOf<AskBookEvent>()

        useCase.execute(
            request(generator).copy(
                mode = AskBookMode.BACKGROUND_KNOWLEDGE,
                snapshot = null,
                maxVisibleChapterIndex = 0,
            ),
        ).collect(events::add)

        val completed = events.last() as AskBookEvent.Completed
        assertEquals("后台答案", completed.result.answer)
        assertEquals("后台知识库 · 已读至第1章", completed.result.scope)
        assertEquals(listOf("后台知识材料"), generator.received.last().map { it.content })
    }

    @Test
    fun backgroundKnowledgeWithoutReadProgressStopsBeforeGenerator() = runBlocking {
        val generator = FakeGenerator(listOf("不应生成"))
        val useCase = AskBookUseCase(
            FakeMaterialSource(),
            FakeBackgroundSource(),
            AiCache(FakeCacheDao()),
            AiAccessGate(),
        )
        val events = mutableListOf<AskBookEvent>()

        useCase.execute(
            request(generator).copy(
                mode = AskBookMode.BACKGROUND_KNOWLEDGE,
                snapshot = null,
                maxVisibleChapterIndex = -1,
            ),
        ).collect(events::add)

        assertEquals(0, generator.calls)
        assertTrue((events.single() as AskBookEvent.Failed).message.startsWith("NO_READ_PROGRESS"))
    }

    @Test
    fun incompleteKnowledgeAddsDeterministicSourceCaveatWhenModelOmitsLabels() = runBlocking {
        val material = AskMaterial(
            messages = listOf(ChatMessage("user", "后台知识材料")),
            excerpts = emptyList(),
            overviewInsufficient = false,
            scope = "后台知识库 · 17/54 章 · 允许模型补充",
            knowledgeComplete = false,
            allowModelSupplement = true,
        )
        val generator = FakeGenerator(listOf("《天龙八部》主要写北宋时期江湖恩怨。"))
        val useCase = AskBookUseCase(
            FakeMaterialSource(),
            FakeBackgroundSource(material),
            AiCache(FakeCacheDao()),
            AiAccessGate(),
        )

        val events = mutableListOf<AskBookEvent>()
        useCase.execute(
            request(generator).copy(
                mode = AskBookMode.BACKGROUND_KNOWLEDGE,
                snapshot = null,
                maxVisibleChapterIndex = 0,
                source = AiSource.CLOUD,
            ),
        ).collect(events::add)

        val result = (events.last() as AskBookEvent.Completed).result
        assertFalse(result.knowledgeComplete)
        assertTrue(result.allowModelSupplement)
        assertTrue(result.answer.contains("【来源说明】"))
        assertTrue(result.answer.contains("在线模型知识"))
        assertTrue(result.answer.contains("没有进行实时网页搜索"))
    }

    private fun request(
        generator: TextGenerator,
        question: String = "问题",
        tool: ReadPrompts.Tool? = null,
    ) = AskBookRequest(
        bookId = "book-1",
        title = "测试书",
        author = "作者",
        question = question,
        modelQuestion = question,
        searchHint = question,
        mode = AskBookMode.READER_CONTEXT,
        snapshot = AiCorpus.Snapshot(
            bookKey = "book-1",
            chapters = listOf(BookChapter(0, "第一章", "第一段原文第二段原文")),
            pos = ReadPos(0, 0.5),
        ),
        source = AiSource.LOCAL,
        bookPolicy = BookAiPolicy.FOLLOW_GLOBAL,
        guardEnabled = true,
        maxVisibleChapterIndex = 0,
        history = emptyList(),
        generator = generator,
        tool = tool,
    )

    private class FakeMaterialSource(
        private val askMaterial: AskMaterial? = null,
        private val toolMaterial: ToolMaterial? = null,
    ) : BookQaMaterialSource {
        override suspend fun ask(
            question: String,
            snap: AiCorpus.Snapshot,
            title: String,
            author: String,
            guard: Boolean,
            history: List<Pair<String, String>>,
            bookKey: String,
            searchHint: String,
        ): AskMaterial = requireNotNull(askMaterial)

        override suspend fun tool(
            tool: ReadPrompts.Tool,
            snap: AiCorpus.Snapshot,
            title: String,
            author: String,
            guard: Boolean,
            bookKey: String,
        ): ToolMaterial? = toolMaterial
    }

    private class FakeGenerator(
        private val chunks: List<String>,
    ) : TextGenerator {
        override val label: String = "fake"
        override val cacheTag: String = "fake/model"
        var calls: Int = 0
        val received = mutableListOf<List<ChatMessage>>()

        override fun stream(
            messages: List<ChatMessage>,
            maxTokens: Int?,
            temperature: Double?,
        ): Flow<AiChunk> {
            calls++
            received += messages
            return flow {
                chunks.forEach { emit(AiChunk.Text(it)) }
                emit(AiChunk.Done)
            }
        }
    }

    private class FakeBackgroundSource(
        private val material: AskMaterial? = null,
    ) : BackgroundBookMaterialSource {
        override suspend fun ask(
            bookId: String,
            title: String,
            author: String,
            question: String,
            guard: Boolean,
            maxVisibleChapterIndex: Int,
            history: List<Pair<String, String>>,
            searchHint: String,
        ): AskMaterial = requireNotNull(material)
    }

    private class FakeCacheDao : AiCacheDao {
        private val values = mutableMapOf<String, AiCacheEntity>()

        override suspend fun get(key: String): AiCacheEntity? = values[key]

        override suspend fun put(e: AiCacheEntity) {
            values[e.cacheKey] = e
        }

        override suspend fun delete(key: String) {
            values.remove(key)
        }

        override suspend fun clearKind(kind: String) {
            values.values.removeAll { it.kind == kind }
        }

        override suspend fun clear() {
            values.clear()
        }

        override suspend fun count(): Int = values.size

        override suspend fun trim(keep: Int) {
            if (values.size > keep) {
                values.entries
                    .sortedByDescending { it.value.createdAt }
                    .drop(keep)
                    .forEach { values.remove(it.key) }
            }
        }
    }
}
