package com.booknext.app.data.local.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BundledSqliteFts5Test {
    @Test
    fun bundledSqliteCreatesAndQueriesFts5() {
        BundledSQLiteDriver().open(":memory:").use { connection ->
            connection.prepare(KnowledgeSearchSchema.CREATE_FTS5).use { it.step() }
            connection.prepare(
                "INSERT INTO `${KnowledgeSearchSchema.TABLE}` " +
                    "(docId, bookId, chapterIndex, title, body) VALUES (?, ?, ?, ?, ?)",
            ).use { statement ->
                statement.bindText(1, "doc-1")
                statement.bindText(2, "book-1")
                statement.bindLong(3, 3)
                statement.bindText(4, "人物")
                statement.bindText(5, "林风 青云宗 外门 弟子")
                statement.step()
            }
            connection.prepare(
                "SELECT COUNT(*) FROM `${KnowledgeSearchSchema.TABLE}` " +
                    "WHERE `${KnowledgeSearchSchema.TABLE}` MATCH ?",
            ).use { statement ->
                statement.bindText(1, "\"林风\" OR \"青云宗\"")
                assertTrue(statement.step())
                assertEquals(1, statement.getInt(0))
            }
        }
    }
}
