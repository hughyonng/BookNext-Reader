package com.booknext.app.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.offline.LlamaNative
import com.booknext.app.offline.NativeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalVectorEmbeddingTest {
    @Test
    fun bgeGgufProducesNormalizedSemanticEmbedding() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = VectorModelStore(context)
        val model = VectorModels.BGE_SMALL_ZH
        assertTrue("BGE Small GGUF is not installed on this test device", store.isReady(model))
        assertEquals(NativeStatus.Ready, LlamaNative.status)
        val settings = VectorSettings(context)
        settings.selectModel(model)
        val service = LocalVectorEmbeddingService(store, settings)

        val relatedA = kotlinx.coroutines.runBlocking {
            service.embed("工作组进村调查粮食收成和土地情况")
        }
        val relatedB = kotlinx.coroutines.runBlocking {
            service.embed("基层干部到村里了解生产情况")
        }
        val unrelated = kotlinx.coroutines.runBlocking {
            service.embed("天气晴朗，院子里开满了花")
        }
        assertEquals(model.dimensions, relatedA.size)
        assertEquals(model.dimensions, relatedB.size)
        assertTrue(cosineSimilarity(relatedA, relatedB) > cosineSimilarity(relatedA, unrelated))
        service.release()
    }
}
