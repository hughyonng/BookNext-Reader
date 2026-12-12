package com.booknext.app.assistant.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplicitMutationIntentTest {
    @Test
    fun recognizesExplicitLowRiskRequests() {
        assertTrue(ExplicitMutationIntent.matches("把字号调大一点", "app.setReaderStyle"))
        assertTrue(ExplicitMutationIntent.matches("increase font size", "app.setReaderStyle"))
        assertTrue(ExplicitMutationIntent.matches("把《活着》加入收藏", "library.setFavorite"))
        assertTrue(ExplicitMutationIntent.matches("把《活着》移到文学分类", "library.setCategory"))
        assertTrue(
            ExplicitMutationIntent.matches(
                "记住我以后喜欢简洁回答",
                "memory.rememberPreference",
            ),
        )
    }

    @Test
    fun contextDiscussionDoesNotBecomeMutationIntent() {
        assertFalse(ExplicitMutationIntent.matches("这本书讲了什么", "app.setReaderStyle"))
        assertFalse(ExplicitMutationIntent.matches("字号是什么意思", "library.setFavorite"))
        assertFalse(ExplicitMutationIntent.matches("分类有什么作用", "memory.rememberPreference"))
    }
}
