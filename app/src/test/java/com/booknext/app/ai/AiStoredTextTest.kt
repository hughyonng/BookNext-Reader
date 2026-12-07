package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

/** 模型 / 地址存成空串时也要回退默认值，否则界面上的模型名会是空白 */
class AiStoredTextTest {
    @Test fun blankFallsBackToDefault() {
        assertEquals("hy4-flash", AiStoredText.orDefault(null, "hy4-flash"))
        assertEquals("hy4-flash", AiStoredText.orDefault("", "hy4-flash"))
        assertEquals("hy4-flash", AiStoredText.orDefault("   ", "hy4-flash"))
    }

    @Test fun filledValueWins() {
        assertEquals("glm-5.3", AiStoredText.orDefault("glm-5.3", "hy4-flash"))
    }
}
