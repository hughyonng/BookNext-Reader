package com.booknext.app.di

import android.content.Context
import androidx.room.Room
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.BilingualSentenceTranslationDao
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.BilingualTranslationDao
import com.booknext.app.data.local.db.AnnotationDao
import com.booknext.app.data.local.db.ReadingSessionDao
import com.booknext.app.data.local.prefs.ReaderPrefs
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.data.repository.AnnotationRepository
import com.booknext.app.data.repository.BookRepository
import com.booknext.app.data.repository.ReadingSessionRepository
import com.booknext.app.data.service.BookFileService
import com.booknext.app.data.service.CoverService
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext ctx: Context): AppDatabase =
        Room.databaseBuilder(ctx, AppDatabase::class.java, "booknext.db")
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
            )
            .build()

    @Provides fun provideBookDao(db: AppDatabase): BookDao = db.bookDao()
    @Provides fun provideAnnotationDao(db: AppDatabase): AnnotationDao = db.annotationDao()
    @Provides fun provideReadingSessionDao(db: AppDatabase): ReadingSessionDao = db.readingSessionDao()
    @Provides fun provideAiCacheDao(db: AppDatabase): com.booknext.app.ai.AiCacheDao = db.aiCacheDao()
    @Provides fun provideBilingualTranslationDao(db: AppDatabase): BilingualTranslationDao = db.bilingualTranslationDao()
    @Provides fun provideBilingualSentenceTranslationDao(db: AppDatabase): BilingualSentenceTranslationDao = db.bilingualSentenceTranslationDao()

    // ── Prefs ─────────────────────────────────────────────

    @Provides @Singleton
    fun provideUiPrefs(@ApplicationContext ctx: Context): UiPrefs = UiPrefs(ctx)

    @Provides @Singleton
    fun provideReaderPrefs(@ApplicationContext ctx: Context): ReaderPrefs = ReaderPrefs(ctx)

    // ── Repositories ──────────────────────────────────────

    @Provides @Singleton
    fun provideBookRepository(
        bookDao: BookDao,
        bookFileService: BookFileService,
        coverService: CoverService,
        @ApplicationContext ctx: Context,
    ): BookRepository = BookRepository(bookDao, bookFileService, coverService, ctx)

    @Provides @Singleton
    fun provideAnnotationRepository(dao: AnnotationDao): AnnotationRepository =
        AnnotationRepository(dao)

    @Provides @Singleton
    fun provideReadingSessionRepository(dao: ReadingSessionDao): ReadingSessionRepository =
        ReadingSessionRepository(dao)
}
