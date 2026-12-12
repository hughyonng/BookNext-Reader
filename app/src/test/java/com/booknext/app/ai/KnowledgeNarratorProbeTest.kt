package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeNarratorProbeTest {
    private val chapter = BookChapter(
        index = 5,
        title = "第四章",
        text = "我回头看了一眼。难道小阳就不怕咯？我摇了摇头，继续往前走。",
    )

    @Test
    fun acceptsNarratorOnlyWhenNameAndEvidenceExistInSource() {
        val result = KnowledgeNarratorProbe.parse(
            """<NARRATOR name="洛小阳" evidence="难道小阳就不怕咯？"/>""",
            listOf(chapter),
        )
        assertEquals("洛小阳", result?.name)
        assertEquals(5, result?.chapterIndex)
        assertEquals("难道小阳就不怕咯", result?.evidence)
    }

    @Test
    fun returnsNullForThirdPersonOrUncertain() {
        assertNull(
            KnowledgeNarratorProbe.parse(
                """<NARRATOR name=""/>""",
                listOf(chapter),
            ),
        )
    }

    @Test
    fun rejectsNarratorWithoutEvidenceContainingName() {
        assertNull(
            KnowledgeNarratorProbe.parse(
                """<NARRATOR name="洛小阳" evidence="我回头看了一眼"/>""",
                listOf(chapter),
            ),
        )
    }

    @Test
    fun promptRequiresConcreteNameEvenWhenNarrationUsesFirstPerson() {
        val prompt = KnowledgeNarratorProbe.messages(
            title = "测试书",
            author = "作者",
            chapters = listOf(chapter),
        ).joinToString("\n") { it.content }
        assertTrue(prompt.contains("必须返回该姓名或小名"))
        assertTrue(prompt.contains("找不到任何指向叙述者的姓名"))
    }

    @Test
    fun cacheFingerprintChangesWithModelOrContent() {
        val sameModel = KnowledgeNarratorProbe.fingerprint("model-a", listOf(chapter))
        assertEquals(sameModel, KnowledgeNarratorProbe.fingerprint("model-a", listOf(chapter)))
        assertNotEquals(sameModel, KnowledgeNarratorProbe.fingerprint("model-b", listOf(chapter)))
        assertNotEquals(
            sameModel,
            KnowledgeNarratorProbe.fingerprint("model-a", listOf(chapter.copy(text = "我换了正文。"))),
        )
    }
}
