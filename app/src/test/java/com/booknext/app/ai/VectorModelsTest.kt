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
        assertEquals(
            "https://huggingface.co/Xenova/bge-m3/resolve/main/onnx/model_quantized.onnx",
            VectorModels.BGE_M3.modelUrl,
        )
    }
}
