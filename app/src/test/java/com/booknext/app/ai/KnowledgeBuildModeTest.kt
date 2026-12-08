package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeBuildModeTest {
    @Test
    fun efficiencyUsesOnePassForCloudAndMultiPassForLocal() {
        val mode = KnowledgeBuildMode.EFFICIENCY

        assertFalse(mode.usesMultiPass(localModel = false))
        assertTrue(mode.usesMultiPass(localModel = true))
    }

    @Test
    fun speedAlwaysUsesMultiPass() {
        assertTrue(KnowledgeBuildMode.SPEED.usesMultiPass(localModel = false))
        assertTrue(KnowledgeBuildMode.SPEED.usesMultiPass(localModel = true))
    }

    @Test
    fun unknownStoredValueFallsBackToEfficiency() {
        assertEquals(KnowledgeBuildMode.EFFICIENCY, KnowledgeBuildMode.parse(null))
        assertEquals(KnowledgeBuildMode.EFFICIENCY, KnowledgeBuildMode.parse("unknown"))
        assertEquals(KnowledgeBuildMode.SPEED, KnowledgeBuildMode.parse("speed"))
    }
}
