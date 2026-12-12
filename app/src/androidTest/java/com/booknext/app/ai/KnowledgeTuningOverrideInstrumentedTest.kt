package com.booknext.app.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 默认跳过；通过显式参数保存单个服务商的知识库参数。 */
@RunWith(AndroidJUnit4::class)
class KnowledgeTuningOverrideInstrumentedTest {
    @Test
    fun overrideProviderKnowledgeTuning() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("tuneKnowledgeModel") == "1")
        val providerId = requireNotNull(args.getString("provider"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entry = EntryPointAccessors.fromApplication(context, KnowledgeEvaluationEntryPoint::class.java)
        val tuning = KnowledgeTuning(
            blockChapters = args.getInt("block", 10),
            batchChapters = args.getInt("batch", 2),
            inputCharLimit = args.getInt("input", 12_000),
            concurrency = args.getInt("concurrency", 1),
            outputTokensPerChapter = args.getInt("outputPerChapter", 3_000),
            outputTokenLimit = args.getInt("outputLimit", 6_000),
        )
        entry.settings().setKnowledgeTuning(providerId, tuning)
        assertEquals(
            tuning.normalized(),
            entry.settings().configFor(
                requireNotNull(entry.settings().providerById(providerId)),
            ).knowledgeTuning,
        )
    }
}
