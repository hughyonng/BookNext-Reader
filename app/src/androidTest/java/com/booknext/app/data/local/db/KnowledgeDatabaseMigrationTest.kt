package com.booknext.app.data.local.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KnowledgeDatabaseMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun migrate15To16KeepsDatabaseOpenWithOptionalFts() {
        helper.createDatabase(TEST_DB, 15).close()
        val db = helper.runMigrationsAndValidate(
            TEST_DB,
            16,
            true,
            AppDatabase.MIGRATION_15_16,
        )
        val ftsExists = db.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=?",
            arrayOf(KnowledgeSearchSchema.TABLE),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0) > 0
        }
        if (ftsExists) {
            db.execSQL(
                "INSERT INTO `${KnowledgeSearchSchema.TABLE}` " +
                    "(docId, bookId, chapterIndex, title, body) VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any?>("doc-1", "book-1", 3, "人物", "林风 青云宗 外门 弟子"),
            )
            val matched = db.query(
                "SELECT COUNT(*) FROM `${KnowledgeSearchSchema.TABLE}` WHERE `${KnowledgeSearchSchema.TABLE}` MATCH ?",
                arrayOf("\"林风\" OR \"青云宗\""),
            ).use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }
            assertEquals(1, matched)
        } else {
            // Android 系统 SQLite 可以不编译 FTS 扩展；生产代码会回退到快照内检索。
            assertEquals(0, db.query("SELECT COUNT(*) FROM sqlite_master WHERE name=?", arrayOf(KnowledgeSearchSchema.TABLE)).use {
                it.moveToFirst()
                it.getInt(0)
            })
        }
        db.close()
    }

    private companion object {
        const val TEST_DB = "knowledge-migration-test"
    }
}
