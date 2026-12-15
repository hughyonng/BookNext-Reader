package com.booknext.app.ai

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 显式从当前书库正文的显式别名句回填证据化别名；普通测试不会调用。 */
@RunWith(AndroidJUnit4::class)
class KnowledgeAliasBackfillProductionInstrumentedTest {
    @Test
    fun backfillInstalledLibrary(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("kbAliasBackfill") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entry = EntryPointAccessors.fromApplication(
            context.applicationContext,
            KnowledgeP0EntryPoint::class.java,
        )
        var books = 0
        var scanned = 0
        var candidates = 0
        var inserted = 0
        var conflicts = 0
        for (book in entry.books().observeAll().first()) {
            val label = listOf("活着", "天龙八部", "白夜行", "白鹿原", "百年孤独")
                .firstOrNull { book.title.contains(it) } ?: continue
            val chapters = entry.content().load(book.bookId)
            val result = entry.explicitAliasBackfill().backfill(book.bookId, chapters)
            Log.i(
                "BookNextAliasBackfill",
                "ALIAS_BACKFILL book=$label chapters=${result.scannedChapters} " +
                    "candidates=${result.extractedCandidates} evidence=${result.evidenceWritten} " +
                    "inserted=${result.aliasesInserted} conflicts=${result.conflicts} " +
                    "links=${result.suspectedLinksAdded} missingIdentity=${result.chaptersWithoutIdentity}",
            )
            books++
            scanned += result.scannedChapters
            candidates += result.extractedCandidates
            inserted += result.aliasesInserted
            conflicts += result.conflicts
        }
        check(books == 5) { "只扫描了 $books 本书" }
        Log.i(
            "BookNextAliasBackfill",
            "ALIAS_BACKFILL_TOTAL books=$books chapters=$scanned candidates=$candidates " +
                "inserted=$inserted conflicts=$conflicts",
        )
    }
}
