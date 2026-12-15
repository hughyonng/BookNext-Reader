package com.booknext.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.booknext.app.data.local.db.KnowledgeBuildStatus
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 显式对真实书库执行 P0 幂等对账；普通验收测试不会调用。 */
@RunWith(AndroidJUnit4::class)
class KnowledgeP0ProductionInstrumentedTest {
    @Test
    fun reconcileInstalledLibrary(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("kbP0Reconcile") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KnowledgeP0EntryPoint::class.java,
        )
        val expectedBody = mapOf(
            "活着" to 12,
            "天龙八部" to 51,
            "白夜行" to 20,
            "白鹿原" to 34,
            "百年孤独" to 26,
        )
        var matched = 0
        var quarantinedAliases = 0
        for (book in entry.books().observeAll().first()) {
            val label = expectedBody.keys.firstOrNull { book.title.contains(it) } ?: continue
            val chapters = entry.content().load(book.bookId)
            val result = entry.reconciler().reconcile(book.bookId, chapters)
            quarantinedAliases += result.invalidAliasesQuarantined
            val state = entry.buildStates().stateFor(book.bookId)
                ?: error("${book.title} 缺少 book_knowledge_state")
            val unresolvedAliases = entry.eventGraph().ambiguousAliases(book.bookId)
            val summary = entry.statusService().status(book.bookId)
                ?: error("${book.title} 缺少知识库状态摘要")
            Log.i(
                "BookNextP0",
                "P0_RECONCILE book=${book.title} body=${result.bodyChapters} " +
                    "done=${result.doneChapters} stateTotal=${state.totalChapters} " +
                    "stateDone=${state.doneChapters} status=${state.status} " +
                    "ambiguities=$unresolvedAliases resolved=${result.aliasResolutionsAdded} " +
                    "quarantined=${result.invalidAliasesQuarantined} " +
                    "summary=${summary.doneChapters}/${summary.totalChapters} ready=${summary.ready}",
            )
            check(result.bodyChapters == expectedBody.getValue(label)) {
                "${book.title} 正文分母应为 ${expectedBody.getValue(label)}，实际 ${result.bodyChapters}"
            }
            check(state.totalChapters == expectedBody.getValue(label)) {
                "${book.title} 持久化分母未同步"
            }
            check(state.status == KnowledgeBuildStatus.COMPLETED && state.doneChapters == state.totalChapters) {
                "${book.title} 对账后完成状态不一致：${state.doneChapters}/${state.totalChapters} ${state.status}"
            }
            check(unresolvedAliases == 0) {
                "${book.title} 仍有 $unresolvedAliases 组高置信别名冲突"
            }
            check(summary.totalChapters == expectedBody.getValue(label) &&
                summary.doneChapters == summary.totalChapters &&
                summary.ready
            ) {
                "${book.title} 状态服务未就绪：${summary.doneChapters}/${summary.totalChapters} " +
                    "issues=${summary.integrityIssues} aliases=${summary.ambiguousAliases}"
            }
            matched++
        }
        check(matched == expectedBody.size) { "只对账了 $matched 本书，预期 ${expectedBody.size} 本" }
        Log.i(
            "BookNextP0",
            "P0_RECONCILE_TOTAL books=$matched violations=0 quarantinedAliases=$quarantinedAliases",
        )
    }
}
