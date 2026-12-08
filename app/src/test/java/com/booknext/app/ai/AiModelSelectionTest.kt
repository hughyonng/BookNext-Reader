package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class AiModelSelectionTest {
    @Test
    fun cloudSelectionRoundTrips() {
        val fallback = AiModelSelection(
            source = AiSource.CLOUD,
            providerId = "siliconflow",
            model = "Qwen/Qwen2.5-7B-Instruct",
            localModelId = "gemma4-e4b",
        )
        val value = fallback.copy(providerId = "deepseek", model = "deepseek-flash")
        assertEquals(value, AiModelSelection.parse(value.key, fallback))
    }

    @Test
    fun localSelectionKeepsIndependentOnlineChoice() {
        val fallback = AiModelSelection(
            source = AiSource.CLOUD,
            providerId = "deepseek",
            model = "deepseek-flash",
            localModelId = "gemma4-e4b",
        )
        val local = fallback.copy(source = AiSource.LOCAL)
        assertEquals(local, AiModelSelection.parse("local:gemma4-e4b", fallback))
    }
}
