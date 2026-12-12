package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEventRecallGuardTest {
    @Test
    fun retainsStrongStateChangesAndDropsMicroActions() {
        val candidates = listOf(
            KnowledgeEvidenceCandidate(
                quote = "单仲山天灵盖碎裂，死于非命。",
                text = "乔峰杀死单仲山",
                participants = listOf("乔峰", "单仲山"),
            ),
            KnowledgeEvidenceCandidate(
                quote = "从今而后，我是萧峰，不是乔峰了。",
                text = "乔峰改名萧峰",
                participants = listOf("乔峰", "阿朱"),
            ),
            KnowledgeEvidenceCandidate(
                quote = "你们即刻退兵罢！",
                text = "段誉命令神农帮退兵",
                participants = listOf("段誉", "司空玄"),
            ),
            KnowledgeEvidenceCandidate(
                quote = "许秀云走进房间。",
                text = "许秀云走进房间",
                participants = listOf("许秀云"),
            ),
        )

        val retained = KnowledgeEventRecallGuard.retain(candidates)

        assertEquals(3, retained.size)
        assertTrue(retained.none { it.text.contains("走进房间") })
    }

    @Test
    fun keepsStateChangeEvenWhenDescriptionStartsWithAMicroAction() {
        val candidate = KnowledgeEvidenceCandidate(
            quote = "他拿起密信，看到里面写着退兵命令。",
            text = "他拿起密信并发现退兵命令",
            participants = listOf("许茂"),
        )

        assertEquals(listOf(candidate), KnowledgeEventRecallGuard.retain(listOf(candidate)))
    }
}
