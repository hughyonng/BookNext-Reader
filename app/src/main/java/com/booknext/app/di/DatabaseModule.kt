package com.booknext.app.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.booknext.app.data.local.db.AppDatabase
import com.booknext.app.data.local.db.BilingualSentenceTranslationDao
import com.booknext.app.data.local.db.BookDao
import com.booknext.app.data.local.db.ChapterDao
import com.booknext.app.data.local.db.ChapterSummaryDao
import com.booknext.app.data.local.db.ChapterCharacterDao
import com.booknext.app.data.local.db.ChapterLayerSummaryDao
import com.booknext.app.data.local.db.ChapterPlaceDao
import com.booknext.app.data.local.db.ChapterKnowledgeStatusDao
import com.booknext.app.data.local.db.BookKnowledgeRevisionDao
import com.booknext.app.data.local.db.KnowledgeBuildStateDao
import com.booknext.app.data.local.db.KnowledgeEntityGraphDao
import com.booknext.app.data.local.db.KnowledgeEventGraphDao
import com.booknext.app.data.local.db.KnowledgeDependencyDao
import com.booknext.app.data.local.db.KnowledgeMergeProvenanceDao
import com.booknext.app.data.local.db.KnowledgeLocalPassDao
import com.booknext.app.data.local.db.KnowledgeExtractionAttemptDao
import com.booknext.app.data.local.db.ChapterSourceMetaDao
import com.booknext.app.data.local.db.EntityAttributeDao
import com.booknext.app.data.local.db.KnowledgeAliasResolutionDao
import com.booknext.app.data.local.db.KnowledgeRelationGraphDao
import com.booknext.app.data.local.db.BilingualTranslationDao
import com.booknext.app.data.local.db.AnnotationDao
import com.booknext.app.data.local.db.ReadingSessionDao
import com.booknext.app.data.local.prefs.ReaderPrefs
import com.booknext.app.data.local.prefs.UiPrefs
import com.booknext.app.data.repository.AnnotationRepository
import com.booknext.app.data.repository.KnowledgeRelationQuestionService
import com.booknext.app.data.repository.BookRepository
import com.booknext.app.data.repository.ChapterRepository
import com.booknext.app.data.repository.ChapterKnowledgeRepository
import com.booknext.app.data.repository.KnowledgePassageStore
import com.booknext.app.data.repository.KnowledgeSearchIndexer
import com.booknext.app.data.repository.KnowledgeVectorStore
import com.booknext.app.data.repository.ReadingSessionRepository
import com.booknext.app.domain.bookqa.BookRelationAnswerSource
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
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_13_14,
                AppDatabase.MIGRATION_14_15,
                AppDatabase.MIGRATION_15_16,
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
                AppDatabase.MIGRATION_20_21,
                AppDatabase.MIGRATION_21_22,
                AppDatabase.MIGRATION_22_23,
                AppDatabase.MIGRATION_23_24,
                AppDatabase.MIGRATION_24_25,
                AppDatabase.MIGRATION_25_26,
                AppDatabase.MIGRATION_26_27,
                AppDatabase.MIGRATION_27_28,
                AppDatabase.MIGRATION_28_29,
                AppDatabase.MIGRATION_29_30,
                AppDatabase.MIGRATION_30_31,
            )
            // 研究分支体验包专用：如果设备上留有版本号比当前代码更高的旧测试数据库
            // （比如之前某次研究分支的体验包升级到了更高版本号），Room 默认会直接崩溃退出。
            // 只在"降级"这一种场景下清空重建；正常升级路径仍然要求提供明确的 Migration，
            // 不受本行影响。清空只影响本机这一份数据库文件，不影响其它设备或正式版数据。
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()

    @Provides fun provideBookDao(db: AppDatabase): BookDao = db.bookDao()
    @Provides fun provideAnnotationDao(db: AppDatabase): AnnotationDao = db.annotationDao()
    @Provides fun provideReadingSessionDao(db: AppDatabase): ReadingSessionDao = db.readingSessionDao()
    @Provides fun provideAiCacheDao(db: AppDatabase): com.booknext.app.ai.AiCacheDao = db.aiCacheDao()
    @Provides fun provideBilingualTranslationDao(db: AppDatabase): BilingualTranslationDao = db.bilingualTranslationDao()
    @Provides fun provideBilingualSentenceTranslationDao(db: AppDatabase): BilingualSentenceTranslationDao = db.bilingualSentenceTranslationDao()
    @Provides fun provideChapterDao(db: AppDatabase): ChapterDao = db.chapterDao()
    @Provides fun provideChapterSummaryDao(db: AppDatabase): ChapterSummaryDao = db.chapterSummaryDao()
    @Provides fun provideChapterCharacterDao(db: AppDatabase): ChapterCharacterDao = db.chapterCharacterDao()
    @Provides fun provideChapterLayerSummaryDao(db: AppDatabase): ChapterLayerSummaryDao = db.chapterLayerSummaryDao()
    @Provides fun provideChapterPlaceDao(db: AppDatabase): ChapterPlaceDao = db.chapterPlaceDao()
    @Provides fun provideChapterKnowledgeStatusDao(db: AppDatabase): ChapterKnowledgeStatusDao = db.chapterKnowledgeStatusDao()
    @Provides fun provideBookKnowledgeRevisionDao(db: AppDatabase): BookKnowledgeRevisionDao = db.bookKnowledgeRevisionDao()
    @Provides fun provideKnowledgeBuildStateDao(db: AppDatabase): KnowledgeBuildStateDao = db.knowledgeBuildStateDao()
    @Provides fun provideKnowledgeEntityGraphDao(db: AppDatabase): KnowledgeEntityGraphDao = db.knowledgeEntityGraphDao()
    @Provides fun provideKnowledgeEventGraphDao(db: AppDatabase): KnowledgeEventGraphDao = db.knowledgeEventGraphDao()
    @Provides fun provideKnowledgeDependencyDao(db: AppDatabase): KnowledgeDependencyDao = db.knowledgeDependencyDao()
    @Provides fun provideKnowledgeMergeProvenanceDao(db: AppDatabase): KnowledgeMergeProvenanceDao =
        db.knowledgeMergeProvenanceDao()
    @Provides fun provideKnowledgeLocalPassDao(db: AppDatabase): KnowledgeLocalPassDao = db.knowledgeLocalPassDao()
    @Provides fun provideKnowledgeExtractionAttemptDao(db: AppDatabase): KnowledgeExtractionAttemptDao =
        db.knowledgeExtractionAttemptDao()
    @Provides fun provideChapterSourceMetaDao(db: AppDatabase): ChapterSourceMetaDao = db.chapterSourceMetaDao()
    @Provides fun provideEntityAttributeDao(db: AppDatabase): EntityAttributeDao = db.entityAttributeDao()
    @Provides fun provideKnowledgeAliasResolutionDao(db: AppDatabase): KnowledgeAliasResolutionDao =
        db.knowledgeAliasResolutionDao()
    @Provides fun provideKnowledgeRelationGraphDao(db: AppDatabase): KnowledgeRelationGraphDao =
        db.knowledgeRelationGraphDao()
    @Provides fun provideBookRelationAnswerSource(
        service: KnowledgeRelationQuestionService,
    ): BookRelationAnswerSource = service
    @Provides fun provideVocabEntryDao(
        db: AppDatabase,
    ): com.booknext.app.data.local.db.VocabEntryDao =
        db.vocabEntryDao()

    // ── Prefs ──────────────────────────────────────────

    @Provides @Singleton
    fun provideUiPrefs(@ApplicationContext ctx: Context): UiPrefs = UiPrefs(ctx)

    @Provides @Singleton
    fun provideReaderPrefs(@ApplicationContext ctx: Context): ReaderPrefs = ReaderPrefs(ctx)

    // ── Repositories ──────────────────────────────────────────

    @Provides @Singleton
    fun provideBookRepository(
        bookDao: BookDao,
        bookFileService: BookFileService,
        coverService: CoverService,
        @ApplicationContext ctx: Context,
        knowledgePassageStore: KnowledgePassageStore,
        knowledgeSearchIndexer: KnowledgeSearchIndexer,
        knowledgeVectorStore: KnowledgeVectorStore,
    ): BookRepository = BookRepository(
        bookDao,
        bookFileService,
        coverService,
        ctx,
        knowledgePassageStore,
        knowledgeSearchIndexer,
        knowledgeVectorStore,
    )

    @Provides @Singleton
    fun provideAnnotationRepository(dao: AnnotationDao): AnnotationRepository =
        AnnotationRepository(dao)

    @Provides @Singleton
    fun provideChapterRepository(dao: ChapterDao): ChapterRepository =
        ChapterRepository(dao)

    @Provides @Singleton
    fun provideChapterKnowledgeRepository(
        summaryDao: ChapterSummaryDao,
        characterDao: ChapterCharacterDao,
        layerDao: ChapterLayerSummaryDao,
        placeDao: ChapterPlaceDao,
        statusDao: ChapterKnowledgeStatusDao,
        revisionDao: BookKnowledgeRevisionDao,
    ): ChapterKnowledgeRepository =
        ChapterKnowledgeRepository(summaryDao, characterDao, layerDao, placeDao, statusDao, revisionDao)

    @Provides @Singleton
    fun provideReadingSessionRepository(dao: ReadingSessionDao): ReadingSessionRepository =
        ReadingSessionRepository(dao)
}
