package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class VectorModelsTest {
    @Test
    fun catalogContainsTheThreeRequestedModels() {
        assertEquals(3, VectorModels.ALL.map { it.id }.distinct().size)
        assertEquals(512, VectorModels.BGE_SMALL_ZH.dimensions)
        assertEquals(384, VectorModels.MINI_LM.dimensions)
        assertEquals(1024, VectorModels.BGE_M3.dimensions)
        assertEquals(512, VectorModels.BGE_SMALL_ZH.contextTokens)
        assertEquals(256, VectorModels.MINI_LM.contextTokens)
        assertEquals(1024, VectorModels.BGE_M3.contextTokens)
        assertEquals(512, VectorModels.BGE_SMALL_ZH.maxContextTokens)
        assertEquals(256, VectorModels.MINI_LM.maxContextTokens)
        assertEquals(8192, VectorModels.BGE_M3.maxContextTokens)
        assertEquals("为这个句子生成表示以用于检索相关文章：", VectorModels.BGE_SMALL_ZH.queryPrefix)
        assertEquals("", VectorModels.BGE_SMALL_ZH.documentPrefix)
        assertEquals("", VectorModels.BGE_M3.queryPrefix)
        assertEquals(
            "https://huggingface.co/gpustack/bge-m3-GGUF/resolve/main/bge-m3-Q4_K_M.gguf",
            VectorModels.BGE_M3.modelUrl,
        )
        assertEquals("bge-small-zh-v1.5-q8_0.gguf", VectorModels.BGE_SMALL_ZH.fileName)
        assertEquals(437_778_496L, VectorModels.BGE_M3.sizeBytes)
    }
}
