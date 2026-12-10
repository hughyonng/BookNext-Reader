package com.booknext.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEntityContextPolicyTest {
    @Test
    fun rejectsAwardEponymOnlyWhenUsedAsAwardName() {
        val award = "本书获得茅盾文学奖。"
        val start = award.indexOf("茅盾")
        assertTrue(KnowledgeEntityContextPolicy.rejectPersonMention("茅盾", award, start, start + 2))

        val person = "茅盾先生来到会场。"
        val personStart = person.indexOf("茅盾")
        assertFalse(
            KnowledgeEntityContextPolicy.rejectPersonMention(
                "茅盾",
                person,
                personStart,
                personStart + 2,
            ),
        )
    }

    @Test
    fun rejectsPublisherNameAsPerson() {
        val text = "人民文学出版社出版"
        val start = text.indexOf("人民文学出版社")
        assertTrue(
            KnowledgeEntityContextPolicy.rejectPersonMention(
                "人民文学出版社",
                text,
                start,
                start + "人民文学出版社".length,
            ),
        )
    }
}
