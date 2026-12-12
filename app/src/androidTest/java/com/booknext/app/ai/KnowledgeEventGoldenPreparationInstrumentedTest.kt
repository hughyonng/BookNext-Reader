package com.booknext.app.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 校验人工事件金标仍与当前导入正文逐字对齐。
 *
 * 本测试只读书籍正文，不运行模型、不建索引、不写知识库。
 */
@RunWith(AndroidJUnit4::class)
class KnowledgeEventGoldenPreparationInstrumentedTest {
    @Test
    fun validatesTianlongEventGoldenAnchorsAgainstImportedContent() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entry = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KnowledgeEvaluationEntryPoint::class.java,
        )
        val golden = InstrumentationRegistry.getInstrumentation().context.assets
            .open(GOLDEN_ASSET)
            .bufferedReader()
            .use { JSONObject(it.readText()) }
        val bookId = golden.getString("bookId")
        val entity = entry.books().observeAll().first()
            .firstOrNull { it.bookId == bookId }
            ?: error("没有找到事件金标书籍：${golden.getString("title")} / $bookId")
        val chapters = entry.content().load(entity.bookId).associateBy { it.index }
        val goldenChapters = golden.getJSONArray("chapters")
        assertTrue("事件金标至少应覆盖三个章节", goldenChapters.length() >= 3)

        var coreEvents = 0
        var sceneEvents = 0
        var keyItems = 0
        repeat(goldenChapters.length()) { chapterPosition ->
            val goldenChapter = goldenChapters.getJSONObject(chapterPosition)
            val chapterIndex = goldenChapter.getInt("chapterIndex")
            val chapter = chapters[chapterIndex]
                ?: error("章节不存在：$chapterIndex")
            assertEquals(goldenChapter.getString("title"), chapter.title)
            val events = goldenChapter.getJSONArray("events")
            assertTrue("章节 $chapterIndex 没有事件金标", events.length() > 0)
            repeat(events.length()) { eventPosition ->
                val event = events.getJSONObject(eventPosition)
                when (event.getString("importance")) {
                    "CORE" -> coreEvents++
                    "SCENE" -> sceneEvents++
                    else -> error("未知事件等级：${event.getString("importance")}")
                }
                val anchors = event.getJSONArray("evidenceAnchors")
                assertTrue("事件 ${event.getString("id")} 缺少 evidenceAnchors", anchors.length() > 0)
                repeat(anchors.length()) { anchorPosition ->
                    val anchor = anchors.getString(anchorPosition)
                    assertTrue(
                        "事件 ${event.getString("id")} 的锚点不在章节 $chapterIndex：$anchor",
                        chapter.text.contains(anchor),
                    )
                }
            }
            val items = goldenChapter.getJSONArray("items")
            repeat(items.length()) { itemPosition ->
                keyItems++
                val item = items.getJSONObject(itemPosition)
                assertEquals("KEY", item.getString("importance"))
                val names = sequenceOf(item.getString("name"))
                    .plus(
                        item.optJSONArray("aliases")
                            ?.let { aliases ->
                                generateSequence(0) { it + 1 }
                                    .takeWhile { it < aliases.length() }
                                    .map(aliases::getString)
                            }
                            .orEmpty(),
                    )
                assertTrue(
                    "物品 ${item.getString("id")} 在章节 $chapterIndex 没有可定位名称",
                    names.any { name -> chapter.text.contains(name) },
                )
            }
        }

        assertTrue("CORE 事件数量不足", coreEvents >= 20)
        assertTrue("SCENE 事件数量不足", sceneEvents >= 2)
        assertTrue("关键物品数量不足", keyItems >= 6)
    }

    private companion object {
        const val GOLDEN_ASSET = "knowledge-golden/tianlong-v1.json"
    }
}
