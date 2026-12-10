package com.booknext.app.ai

import com.booknext.app.data.local.db.KnowledgeConfidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EventParticipantResolverTest {
    private val xumao = KnowledgeNamedDraft(
        name = "许茂",
        note = "父亲",
        evidence = "许茂",
        aliases = listOf("老许"),
    )
    private val siniang = KnowledgeNamedDraft(
        name = "许四姑娘",
        note = "女儿",
        evidence = "四姑娘",
        aliases = listOf("四姑娘"),
    )

    @Test
    fun directNamesInEvidenceAreHighConfidence() {
        val resolution = EventParticipantResolver.resolve(
            KnowledgeEvidenceCandidate(
                quote = "许茂和四姑娘在堂屋里商量婚事。",
                text = "两人商量婚事",
                participants = emptyList(),
            ),
            listOf(xumao, siniang),
        )
        assertEquals(listOf("许茂", "许四姑娘"), resolution.names)
        assertEquals(KnowledgeConfidence.HIGH.name, resolution.confidence)
        assertEquals("evidence_name", resolution.method)
    }

    @Test
    fun aliasInEvidenceMapsBackToCanonicalCharacter() {
        val resolution = EventParticipantResolver.resolve(
            KnowledgeEvidenceCandidate(
                quote = "老许独自走进院子。",
                text = "老许进院",
            ),
            listOf(xumao),
        )
        assertEquals(listOf("许茂"), resolution.names)
        assertEquals("evidence_name", resolution.method)
    }

    @Test
    fun modelHintsAreMediumConfidenceWhenEvidenceHasNoName() {
        val resolution = EventParticipantResolver.resolve(
            KnowledgeEvidenceCandidate(
                quote = "他把门轻轻关上。",
                text = "他关门",
                participants = listOf("许茂"),
            ),
            listOf(xumao),
        )
        assertEquals(listOf("许茂"), resolution.names)
        assertEquals(KnowledgeConfidence.MEDIUM.name, resolution.confidence)
        assertEquals("model_hint", resolution.method)
    }

    @Test
    fun directEvidenceDoesNotPromoteUnseenModelHints() {
        val resolution = EventParticipantResolver.resolve(
            KnowledgeEvidenceCandidate(
                quote = "许茂独自走进院子。",
                text = "许茂进院",
                participants = listOf("许茂", "许四姑娘"),
            ),
            listOf(xumao, siniang),
        )
        assertEquals(listOf("许茂"), resolution.names)
        assertEquals(KnowledgeConfidence.HIGH.name, resolution.confidence)
        assertEquals("evidence_name", resolution.method)
    }

    @Test
    fun unknownHintsAreNotHardBound() {
        val resolution = EventParticipantResolver.resolve(
            KnowledgeEvidenceCandidate(
                quote = "工作组来到村里。",
                text = "工作组进村",
                participants = listOf("工作组"),
            ),
            listOf(xumao, siniang),
        )
        assertTrue(resolution.names.isEmpty())
        assertEquals("none", resolution.method)
        assertTrue("工作组" in resolution.unresolvedHints)
    }

    @Test
    fun firstPersonAliasMapsToNarrator() {
        val narrator = KnowledgeNamedDraft(
            name = "洛小阳",
            note = "叙述者",
            evidence = "洛小阳",
            aliases = listOf("我", "小阳"),
        )
        val resolution = EventParticipantResolver.resolve(
            KnowledgeEvidenceCandidate(
                quote = "我看见红衣男孩挂在树上。",
                text = "我看见红衣男孩",
                participants = listOf("我"),
            ),
            listOf(narrator),
        )
        assertEquals(listOf("洛小阳"), resolution.names)
        assertEquals(KnowledgeConfidence.HIGH.name, resolution.confidence)
    }

    @Test
    fun directEvidenceAddsSecondParticipantNamedInEventText() {
        val zhang = KnowledgeNamedDraft(
            name = "张哈子",
            note = "匠人",
            evidence = "张哈子",
        )
        val zhao = KnowledgeNamedDraft(
            name = "赵子文",
            note = "同学",
            evidence = "赵子文",
        )
        val resolution = EventParticipantResolver.resolve(
            KnowledgeEvidenceCandidate(
                quote = "张哈子问起失踪的事情。",
                text = "张哈子追问赵子文失踪",
                participants = listOf("张哈子", "赵子文"),
            ),
            listOf(zhang, zhao),
        )
        assertEquals(listOf("张哈子", "赵子文"), resolution.names)
        assertEquals(KnowledgeConfidence.MEDIUM.name, resolution.confidence)
        assertEquals("evidence_and_text_hint", resolution.method)
    }

    @Test
    fun bookLevelNarratorMapsFirstPersonWhenChapterCharactersOmitNarrator() {
        val narrator = KnowledgeNarratorIdentity(
            name = "洛小阳",
            chapterIndex = 5,
            evidence = "难道小阳就不怕咯",
        )
        val resolution = EventParticipantResolver.resolve(
            event = KnowledgeEvidenceCandidate(
                quote = "我看见红衣男孩挂在树上。",
                text = "我看见红衣男孩",
                participants = listOf("我"),
            ),
            characters = emptyList(),
            narrator = narrator,
        )
        assertEquals(listOf("洛小阳"), resolution.names)
        assertEquals(KnowledgeConfidence.HIGH.name, resolution.confidence)
    }
}
