package com.booknext.app.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.offline.LlamaNative
import com.booknext.app.offline.NativeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalVectorEmbeddingTest {
    @Test
    fun bgeGgufProducesNormalizedSemanticEmbedding() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = VectorModelStore(context)
        val settings = VectorSettings(context)
        val model = VectorModels.byId(settings.modelId.value) ?: VectorModels.BGE_SMALL_ZH
        assertTrue("${model.label} GGUF is not installed on this test device", store.isReady(model))
        assertEquals(NativeStatus.Ready, LlamaNative.status)
        settings.selectModel(model)
        val service = LocalVectorEmbeddingService(store, settings)

        val tokenCount = kotlinx.coroutines.runBlocking {
            service.countTokens("工作组进村调查粮食收成和土地情况")
        }
        val relatedA = kotlinx.coroutines.runBlocking {
            service.embedQuery("工作组进村调查粮食收成和土地情况")
        }
        val relatedB = kotlinx.coroutines.runBlocking {
            service.embedQuery("基层干部到村里了解生产情况")
        }
        val unrelated = kotlinx.coroutines.runBlocking {
            service.embedQuery("天气晴朗，院子里开满了花")
        }
        assertTrue(tokenCount > 0)
        assertEquals(model.dimensions, relatedA.size)
        assertEquals(model.dimensions, relatedB.size)
        assertTrue(cosineSimilarity(relatedA, relatedB) > cosineSimilarity(relatedA, unrelated))

        val contextTokens = settings.contextTokensFor(model)
        val overlong = "工作组调查生产情况".repeat(contextTokens)
        val actualTokens = kotlinx.coroutines.runBlocking { service.countTokens(overlong) }
        assumeTrue("tokenizer did not exceed the configured window", actualTokens > contextTokens)
        val failure = runCatching {
            kotlinx.coroutines.runBlocking { service.embed(overlong) }
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("text_too_long"))
        service.release()
    }
}
