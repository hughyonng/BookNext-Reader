package com.booknext.app.data.local.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SqliteVecNativeTest {
    @Test
    fun vec0IsRegisteredOnBundledSqlite() {
        assertTrue(SqliteVecNative.ensureRegistered())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "sqlite-vec-native-${System.nanoTime()}.db")
        val db = BundledSQLiteDriver().open(file.absolutePath)
        try {
            val version = db.prepare("SELECT vec_version()").use { statement ->
                assertEquals(true, statement.step())
                statement.getText(0)
            }
            assertTrue(version.isNotBlank())
            db.prepare("CREATE VIRTUAL TABLE vec_test USING vec0(embedding float[4])").use { it.step() }
            db.prepare("INSERT INTO vec_test(rowid, embedding) VALUES (1, '[1, 0, 0, 0]'), (2, '[0, 1, 0, 0]')").use {
                it.step()
            }
            val rowId = db.prepare(
                "SELECT rowid FROM vec_test WHERE embedding MATCH '[1, 0, 0, 0]' ORDER BY distance LIMIT 1",
            ).use { statement ->
                assertEquals(true, statement.step())
                statement.getInt(0)
            }
            assertEquals(1, rowId)
        } finally {
            db.close()
            file.delete()
        }
    }
}
