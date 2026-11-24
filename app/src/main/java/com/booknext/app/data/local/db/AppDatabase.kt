package com.booknext.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [BookEntity::class, AnnotationEntity::class, ReadingSessionEntity::class],
    version = 4,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun annotationDao(): AnnotationDao
    abstract fun readingSessionDao(): ReadingSessionDao

    companion object {
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS reading_sessions (
                        id TEXT NOT NULL PRIMARY KEY,
                        bookId TEXT NOT NULL,
                        startTime INTEGER NOT NULL,
                        durationSeconds INTEGER NOT NULL,
                        progressPercent REAL NOT NULL,
                        wordsPerMinute INTEGER NOT NULL DEFAULT 0,
                        charsRead INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
            }
        }

        /** v3：books 表加 sha256（去重用）。只加列，不动原有数据，阅读进度和批注都保留 */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN sha256 TEXT")
            }
        }

        /** v4：books 表加 coverColor（按书封面取色的缓存）。只加列 */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN coverColor INTEGER")
            }
        }
    }
}
