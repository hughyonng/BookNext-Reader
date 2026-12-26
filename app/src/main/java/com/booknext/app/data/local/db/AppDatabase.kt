package com.booknext.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import com.booknext.app.ai.KnowledgeBuildTier
import com.booknext.app.ai.KnowledgeCapabilities

@Database(
    entities = [
        BookEntity::class,
        AnnotationEntity::class,
        ReadingSessionEntity::class,
        com.booknext.app.ai.AiCacheEntity::class,
        BilingualTranslationEntity::class,
        BilingualSentenceTranslationEntity::class,
        ChapterEntity::class,
        ChapterSummaryEntity::class,
        ChapterCharacterEntity::class,
        ChapterLayerSummaryEntity::class,
        ChapterPlaceEntity::class,
        ChapterKnowledgeStatusEntity::class,
        BookKnowledgeRevisionEntity::class,
        KnowledgeBuildStateEntity::class,
        KnowledgeRunEventEntity::class,
        ChapterIdentityEntity::class,
        CanonicalEntityEntity::class,
        EntityAliasEntity::class,
        ChapterEntityMentionEntity::class,
        EntitySuspectedLinkEntity::class,
        KnowledgeEvidenceEntity::class,
        KnowledgeFactEntity::class,
        KnowledgeEventEntity::class,
        EventParticipantEntity::class,
        EventSourceEntity::class,
        EventLinkEntity::class,
        KnowledgeBlockEntity::class,
        KnowledgeDependencyEntity::class,
        KnowledgeLocalPassEntity::class,
        KnowledgeExtractionAttemptEntity::class,
        ChapterSourceMetaEntity::class,
        EntityAttributeEntity::class,
        KnowledgeAliasResolutionEntity::class,
        KnowledgeRelationGenerationEntity::class,
        KnowledgeRelationEdgeEntity::class,
        KnowledgeRelationEventEntity::class,
        KnowledgeEntityMergeProvenanceEntity::class,
        VocabEntryEntity::class,
    ],
    version = 31,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun annotationDao(): AnnotationDao
    abstract fun readingSessionDao(): ReadingSessionDao
    abstract fun aiCacheDao(): com.booknext.app.ai.AiCacheDao
    abstract fun bilingualTranslationDao(): BilingualTranslationDao
    abstract fun bilingualSentenceTranslationDao(): BilingualSentenceTranslationDao
    abstract fun chapterDao(): ChapterDao
    abstract fun chapterSummaryDao(): ChapterSummaryDao
    abstract fun chapterCharacterDao(): ChapterCharacterDao
    abstract fun chapterLayerSummaryDao(): ChapterLayerSummaryDao
    abstract fun chapterPlaceDao(): ChapterPlaceDao
    abstract fun chapterKnowledgeStatusDao(): ChapterKnowledgeStatusDao
    abstract fun bookKnowledgeRevisionDao(): BookKnowledgeRevisionDao
    abstract fun knowledgeBuildStateDao(): KnowledgeBuildStateDao
    abstract fun knowledgeEntityGraphDao(): KnowledgeEntityGraphDao
    abstract fun knowledgeEventGraphDao(): KnowledgeEventGraphDao
    abstract fun knowledgeDependencyDao(): KnowledgeDependencyDao
    abstract fun knowledgeLocalPassDao(): KnowledgeLocalPassDao
    abstract fun knowledgeExtractionAttemptDao(): KnowledgeExtractionAttemptDao
    abstract fun chapterSourceMetaDao(): ChapterSourceMetaDao
    abstract fun entityAttributeDao(): EntityAttributeDao
    abstract fun knowledgeAliasResolutionDao(): KnowledgeAliasResolutionDao
    abstract fun knowledgeRelationGraphDao(): KnowledgeRelationGraphDao
    abstract fun knowledgeMergeProvenanceDao(): KnowledgeMergeProvenanceDao
    abstract fun vocabEntryDao(): VocabEntryDao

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

        /** v5：新表 ai_cache（AI 结果缓存）；annotations 加 source（想法来源）。只加表、加列，原有数据都保留 */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `ai_cache` (`cacheKey` TEXT NOT NULL, `kind` TEXT NOT NULL, `value` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`cacheKey`))")
                db.execSQL("ALTER TABLE annotations ADD COLUMN source TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v6：C3 双语段落译文缓存。只新增表，原有书目、笔记、阅读进度都不动。 */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bilingual_translations` (" +
                        "`bookId` TEXT NOT NULL, `chapter` TEXT NOT NULL, `paragraphKey` TEXT NOT NULL, " +
                        "`sourceHash` TEXT NOT NULL, `targetLang` TEXT NOT NULL, `engine` TEXT NOT NULL, " +
                        "`model` TEXT NOT NULL, `promptVersion` INTEGER NOT NULL, `glossaryVersion` INTEGER NOT NULL, " +
                        "`translation` TEXT NOT NULL, `status` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`bookId`,`chapter`,`paragraphKey`,`targetLang`,`engine`,`model`,`promptVersion`,`glossaryVersion`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_bilingual_translations_bookId` ON `bilingual_translations` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_bilingual_translations_bookId_chapter` ON `bilingual_translations` (`bookId`, `chapter`)")
            }
        }

        /** v7：双语缓存补存原文，供导出双语稿使用；旧译文保留，原文标记为空。 */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bilingual_translations ADD COLUMN sourceText TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v8：D6~D7 重新设计（阶段二）。
         *
         * 新增句级缓存表 `bilingual_sentence_translations`（见 [BilingualSentenceSchema]）。
         *
         * 同时清空 `bilingual_translations` 里的旧数据：旧的 paragraphKey 是「章节文件名 +
         * 运行时 DOM 扫描序号 + 文本哈希」拼出来的，扫描序号不稳定，新架构改成基于资源原始字节
         * 解析出的锚点（见 [com.booknext.app.ui.reader.epub.BilingualAnchor]），两种 key
         * 格式不兼容、不能复用旧缓存，所以直接清空重新翻译。书目、笔记、阅读进度等其他表不受
         * 影响。此决定已向用户确认过（设计文档确认问题 2）。
         */
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM bilingual_translations")
                db.execSQL(BilingualSentenceSchema.CREATE_TABLE)
                BilingualSentenceSchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v9：B1 新增持久化章节表 `chapters`（见 [ChapterEntity]）。只新增表，不动其他数据。 */
        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(ChapterSchema.CREATE_TABLE)
                db.execSQL(ChapterSchema.CREATE_INDEX)
            }
        }

        /** v10：B4 新增逐章摘要表 `chapter_summaries`（见 [ChapterSummaryEntity]）和逐章人物记录表
         * `chapter_characters`（见 [ChapterCharacterEntity]）。只新增表，不动其他数据。 */
        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(ChapterSummarySchema.CREATE_TABLE)
                db.execSQL(ChapterSummarySchema.CREATE_INDEX)
                db.execSQL(ChapterCharacterSchema.CREATE_TABLE)
                db.execSQL(ChapterCharacterSchema.CREATE_INDEX_BOOK)
                db.execSQL(ChapterCharacterSchema.CREATE_INDEX_BOOK_NAME)
            }
        }

        /** v11：B5 新增分层摘要表 `chapter_layer_summaries`（见 [ChapterLayerSummaryEntity]）。
         * 只新增表，不动其他数据。 */
        val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(ChapterLayerSummarySchema.CREATE_TABLE)
                db.execSQL(ChapterLayerSummarySchema.CREATE_INDEX)
            }
        }

        /** v12：B8 新增逐章地点记录表 `chapter_places`（见 [ChapterPlaceEntity]），给防剧透的
         * 「已知实体表」用。只新增表，不动其他数据。 */
        val MIGRATION_11_12 = object : androidx.room.migration.Migration(11, 12) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(ChapterPlaceSchema.CREATE_TABLE)
                db.execSQL(ChapterPlaceSchema.CREATE_INDEX_BOOK)
                db.execSQL(ChapterPlaceSchema.CREATE_INDEX_BOOK_NAME)
            }
        }

        /**
         * v13：A7 复核修复新增章节知识抽取状态表 `chapter_knowledge_status`（见
         * [ChapterKnowledgeStatusEntity]）和知识库修订号表 `book_knowledge_revision`（见
         * [BookKnowledgeRevisionEntity]）。之前「这一章完成没完成」只看 `chapter_summaries`
         * 有没有一行，没法区分摘要和人物哪个真的成功、没法限制重试次数、重启应用就丢失失败记录；
         * 缓存键也没有办法反映"知识库内容变了但章节数没变"的情况。只新增表，不动其他数据。
         */
        val MIGRATION_12_13 = object : androidx.room.migration.Migration(12, 13) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(ChapterKnowledgeStatusSchema.CREATE_TABLE)
                db.execSQL(ChapterKnowledgeStatusSchema.CREATE_INDEX_BOOK)
                db.execSQL(BookKnowledgeRevisionSchema.CREATE_TABLE)
            }
        }

        /**
         * v14：持久化书级知识库任务状态、运行事件和稳定章节身份。
         * 只新增表，不改旧知识数据；旧章节的 stableChapterId 在后台接管任务中分配。
         */
        val MIGRATION_13_14 = object : androidx.room.migration.Migration(13, 14) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(KnowledgeBuildStateSchema.CREATE_STATE)
                db.execSQL(KnowledgeBuildStateSchema.CREATE_RUN_EVENTS)
                db.execSQL(KnowledgeBuildStateSchema.CREATE_IDENTITY)
                KnowledgeBuildStateSchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v15：实体、证据、事件和依赖图。只新增表，旧知识读取路径保持不变。 */
        val MIGRATION_14_15 = object : androidx.room.migration.Migration(14, 15) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                KnowledgeEntityGraphSchema.CREATE_TABLES.forEach { db.execSQL(it) }
                KnowledgeEntityGraphSchema.CREATE_INDICES.forEach { db.execSQL(it) }
                KnowledgeEventGraphSchema.CREATE_TABLES.forEach { db.execSQL(it) }
                KnowledgeEventGraphSchema.CREATE_INDICES.forEach { db.execSQL(it) }
                db.execSQL(KnowledgeDependencySchema.CREATE_BLOCKS)
                db.execSQL(KnowledgeDependencySchema.CREATE_DEPENDENCIES)
                KnowledgeDependencySchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v16：知识 FTS5 索引。虚拟表由原生 SQL 管理，Room 实体表结构不变。 */
        val MIGRATION_15_16 = object : androidx.room.migration.Migration(15, 16) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                // FTS5 使用独立的 knowledge_search.db（BundledSQLiteDriver）；
                // 主数据库只提升版本号，不依赖系统 SQLite 是否包含 FTS 模块。
            }
        }

        /** v17：本地小模型逐章三遍抽取的断点缓存。只新增表，旧知识数据保持不变。 */
        val MIGRATION_16_17 = object : androidx.room.migration.Migration(16, 17) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(KnowledgeLocalPassSchema.CREATE_TABLE)
                KnowledgeLocalPassSchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v18：逐章持久化每次模型抽取尝试和统一完成度，供截断、质量和进度审计。 */
        val MIGRATION_17_18 = object : androidx.room.migration.Migration(17, 18) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(KnowledgeExtractionAttemptSchema.CREATE_TABLE)
                KnowledgeExtractionAttemptSchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v19：持久化章节来源分类，供知识抽取和完成进度排除明确的前置/版权/目录内容。 */
        val MIGRATION_18_19 = object : androidx.room.migration.Migration(18, 19) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(ChapterSourceMetaSchema.CREATE_TABLE)
                ChapterSourceMetaSchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v20：给事件参与者补置信度、解析方法和去重唯一索引。 */
        val MIGRATION_19_20 = object : androidx.room.migration.Migration(19, 20) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing("event_participants", "confidence", "TEXT NOT NULL DEFAULT 'HIGH'")
                db.addColumnIfMissing("event_participants", "resolutionMethod", "TEXT NOT NULL DEFAULT 'legacy'")
                db.execSQL(
                    "DELETE FROM `event_participants` WHERE `id` NOT IN (" +
                        "SELECT MIN(`id`) FROM `event_participants` GROUP BY `eventId`,`entityId`)",
                )
                db.execSQL("DROP INDEX IF EXISTS `index_event_participants_eventId_entityId`")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_event_participants_eventId_entityId` " +
                        "ON `event_participants` (`eventId`, `entityId`)",
                )
            }
        }

        /** v21：记录每章事件完成度，支持只补抽尚未确认的零事件章节。 */
        val MIGRATION_20_21 = object : androidx.room.migration.Migration(20, 21) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing(
                    table = "chapter_knowledge_status",
                    column = "eventStatus",
                    definition = "TEXT NOT NULL DEFAULT 'legacy_unknown'",
                )
            }
        }

        /** v22：把源文件缺章从模型失败中拆出来，避免误计入重试预算。 */
        val MIGRATION_21_22 = object : androidx.room.migration.Migration(21, 22) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing(
                    table = "book_knowledge_state",
                    column = "sourceMissingChapters",
                    definition = "INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        /** v23：持久化实体属性，先承载物品分类、质量和过滤原因。 */
        val MIGRATION_22_23 = object : androidx.room.migration.Migration(22, 23) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(EntityAttributeSchema.CREATE_TABLE)
                EntityAttributeSchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v24：持久化 evidence 字符坐标、坐标基准和来源，旧数据明确标为待回填。 */
        val MIGRATION_23_24 = object : androidx.room.migration.Migration(23, 24) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing("knowledge_evidence", "charStart", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("knowledge_evidence", "charEnd", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("knowledge_evidence", "sourceContentHash", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing(
                    "knowledge_evidence",
                    "offsetBasis",
                    "TEXT NOT NULL DEFAULT '${KnowledgeEvidenceOffsetBasis.UNKNOWN}'",
                )
                db.addColumnIfMissing(
                    "knowledge_evidence",
                    "offsetSource",
                    "TEXT NOT NULL DEFAULT '${KnowledgeEvidenceOffsetSource.LEGACY_MISSING}'",
                )
            }
        }

        /** v25：记录已处理的高置信别名冲突，区分“同名异义”与仍待人工处理。 */
        val MIGRATION_24_25 = object : androidx.room.migration.Migration(24, 25) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(KnowledgeAliasResolutionSchema.CREATE_TABLE)
                KnowledgeAliasResolutionSchema.CREATE_INDICES.forEach { db.execSQL(it) }
            }
        }

        /** v26：区分未检查、原文明示和原文未写；事件附属证据允许保留来源角色。 */
        val MIGRATION_25_26 = object : androidx.room.migration.Migration(25, 26) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing("knowledge_events", "causeStatus", "TEXT NOT NULL DEFAULT 'UNCHECKED'")
                db.addColumnIfMissing("knowledge_events", "resultStatus", "TEXT NOT NULL DEFAULT 'UNCHECKED'")
                db.addColumnIfMissing("event_sources", "role", "TEXT NOT NULL DEFAULT 'EVENT'")
            }
        }

        /**
         * v27：冻结公共知识契约所需字段。旧派生数据可以清除后重建，因此新增列采用保守默认值，
         * 只回填能从既有事件来源确定性算出的最大证据章和章节生命周期状态。
         */
        val MIGRATION_26_27 = object : androidx.room.migration.Migration(26, 27) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing("canonical_entities", "identityRevealedChapterIndex", "INTEGER")

                db.addColumnIfMissing("entity_aliases", "identityRevealedChapterIndex", "INTEGER")
                db.addColumnIfMissing(
                    "entity_aliases",
                    "sourceType",
                    "TEXT NOT NULL DEFAULT '${KnowledgeAliasSource.LEGACY}'",
                )

                db.addColumnIfMissing("knowledge_events", "coreAction", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing("knowledge_events", "actionObject", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing("knowledge_events", "location", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing("knowledge_events", "storyOrder", "INTEGER")
                db.addColumnIfMissing("knowledge_events", "maxEvidenceChapterIndex", "INTEGER")
                db.addColumnIfMissing(
                    "knowledge_events",
                    "coreActionStatus",
                    "TEXT NOT NULL DEFAULT '${KnowledgeFieldStatus.UNCHECKED.name}'",
                )
                db.addColumnIfMissing(
                    "knowledge_events",
                    "actionObjectStatus",
                    "TEXT NOT NULL DEFAULT '${KnowledgeFieldStatus.UNCHECKED.name}'",
                )
                db.addColumnIfMissing(
                    "knowledge_events",
                    "locationStatus",
                    "TEXT NOT NULL DEFAULT '${KnowledgeFieldStatus.UNCHECKED.name}'",
                )
                db.addColumnIfMissing(
                    "knowledge_events",
                    "storyTimeStatus",
                    "TEXT NOT NULL DEFAULT '${KnowledgeFieldStatus.UNCHECKED.name}'",
                )
                db.addColumnIfMissing(
                    "knowledge_events",
                    "storyOrderStatus",
                    "TEXT NOT NULL DEFAULT '${KnowledgeFieldStatus.UNCHECKED.name}'",
                )
                db.execSQL(
                    "UPDATE `knowledge_events` SET `maxEvidenceChapterIndex`=(" +
                        "SELECT MAX(s.`chapterIndex`) FROM `event_sources` s " +
                        "WHERE s.`eventId`=`knowledge_events`.`eventId`) " +
                        "WHERE `maxEvidenceChapterIndex` IS NULL",
                )

                db.addColumnIfMissing("chapter_facts", "effectiveChapterIndex", "INTEGER")
                db.addColumnIfMissing("chapter_facts", "invalidatedChapterIndex", "INTEGER")
                db.addColumnIfMissing(
                    "chapter_facts",
                    "fieldStatus",
                    "TEXT NOT NULL DEFAULT '${KnowledgeFieldStatus.UNCHECKED.name}'",
                )

                db.addColumnIfMissing(
                    "chapter_knowledge_status",
                    "lifecycleStatus",
                    "TEXT NOT NULL DEFAULT '${ChapterKnowledgeLifecycleStatus.PENDING}'",
                )
                db.addColumnIfMissing("chapter_knowledge_status", "lifecycleReason", "TEXT")
                db.addColumnIfMissing(
                    "chapter_knowledge_status",
                    "firstAvailableAt",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "chapter_knowledge_status",
                    "completedAt",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "chapter_knowledge_status",
                    "inputCharCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "chapter_knowledge_status",
                    "lastDurationMs",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    """
                    UPDATE `chapter_knowledge_status`
                    SET `lifecycleStatus` = CASE
                        WHEN `summaryStatus`='failed' OR `characterStatus`='failed' OR `eventStatus`='failed'
                            THEN '${ChapterKnowledgeLifecycleStatus.FAILED}'
                        WHEN `summaryStatus`='done'
                            AND `characterStatus` IN ('done','empty_confirmed')
                            AND `eventStatus`='empty_confirmed'
                            THEN '${ChapterKnowledgeLifecycleStatus.EMPTY_CONFIRMED}'
                        WHEN `summaryStatus`='done'
                            AND `characterStatus` IN ('done','empty_confirmed')
                            AND `eventStatus`='done'
                            THEN '${ChapterKnowledgeLifecycleStatus.VALID}'
                        WHEN `summaryStatus` IN ('done','empty_confirmed')
                            OR `characterStatus` IN ('done','empty_confirmed')
                            OR `eventStatus` IN ('done','empty_confirmed')
                            THEN '${ChapterKnowledgeLifecycleStatus.PARTIAL}'
                        ELSE '${ChapterKnowledgeLifecycleStatus.PENDING}'
                    END
                    """.trimIndent(),
                )
                db.execSQL(
                    "UPDATE `chapter_knowledge_status` SET `completedAt`=`updatedAt` " +
                        "WHERE `lifecycleStatus` IN (" +
                        "'${ChapterKnowledgeLifecycleStatus.VALID}'," +
                        "'${ChapterKnowledgeLifecycleStatus.EMPTY_CONFIRMED}') " +
                        "AND `completedAt`=0 AND `updatedAt`>0",
                )
                db.execSQL(
                    "UPDATE `chapter_knowledge_status` SET `firstAvailableAt`=`completedAt` " +
                        "WHERE `firstAvailableAt`=0 AND `completedAt`>0",
                )

                db.addColumnIfMissing("knowledge_extraction_attempts", "durationMs", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("knowledge_extraction_attempts", "inputChars", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing(
                    "knowledge_extraction_attempts",
                    "outputEntityCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "knowledge_extraction_attempts",
                    "outputEventCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "knowledge_extraction_attempts",
                    "outputFactCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "knowledge_extraction_attempts",
                    "outputRelationCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing("knowledge_extraction_attempts", "retryCount", "INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "UPDATE `knowledge_extraction_attempts` SET `durationMs`=" +
                        "CASE WHEN `updatedAt`>`startedAt` THEN `updatedAt`-`startedAt` ELSE 0 END " +
                        "WHERE `durationMs`=0",
                )

                db.addColumnIfMissing("book_knowledge_run_events", "phase", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing("book_knowledge_run_events", "mode", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing("book_knowledge_run_events", "model", "TEXT NOT NULL DEFAULT ''")
                db.addColumnIfMissing(
                    "book_knowledge_run_events",
                    "promptVersion",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "book_knowledge_run_events",
                    "schemaVersion",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing("book_knowledge_run_events", "durationMs", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("book_knowledge_run_events", "callCount", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("book_knowledge_run_events", "retryCount", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing("book_knowledge_run_events", "inputChars", "INTEGER NOT NULL DEFAULT 0")
                db.addColumnIfMissing(
                    "book_knowledge_run_events",
                    "outputEntityCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "book_knowledge_run_events",
                    "outputEventCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "book_knowledge_run_events",
                    "outputFactCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "book_knowledge_run_events",
                    "outputRelationCount",
                    "INTEGER NOT NULL DEFAULT 0",
                )
                db.addColumnIfMissing(
                    "book_knowledge_run_events",
                    "firstAvailableAt",
                    "INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        /** v28：章节知识档位与能力位图。旧数据按完整档兼容读取。 */
        val MIGRATION_27_28 = object : androidx.room.migration.Migration(27, 28) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing(
                    "chapter_knowledge_status",
                    "tier",
                    "TEXT NOT NULL DEFAULT '${KnowledgeBuildTier.FULL.name}'",
                )
                db.addColumnIfMissing(
                    "chapter_knowledge_status",
                    "capabilityMask",
                    "INTEGER NOT NULL DEFAULT ${KnowledgeCapabilities.FULL_MASK}",
                )
            }
        }

        /** v29：小说稳定关系 L3 影子账本；不迁移任何历史关系。 */
        val MIGRATION_28_29 = object : androidx.room.migration.Migration(28, 29) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.addColumnIfMissing(
                    "book_knowledge_revision",
                    "relationLedgerGeneration",
                    "TEXT NOT NULL DEFAULT ''",
                )
                db.addColumnIfMissing(
                    "book_knowledge_revision",
                    "builtForKnowledgeRevision",
                    "INTEGER NOT NULL DEFAULT -1",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_relation_generations` (" +
                        "`bookId` TEXT NOT NULL, `generation` TEXT NOT NULL, " +
                        "`sourceKnowledgeRevision` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, " +
                        "`state` TEXT NOT NULL, `relationCount` INTEGER NOT NULL, " +
                        "`eventCount` INTEGER NOT NULL, `promptVersion` INTEGER NOT NULL, " +
                        "`schemaVersion` INTEGER NOT NULL, `ruleVersion` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `completedAt` INTEGER, " +
                        "PRIMARY KEY(`bookId`, `generation`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_knowledge_relation_generations_bookId_state` " +
                        "ON `knowledge_relation_generations` (`bookId`, `state`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_knowledge_relation_generations_sourceKnowledgeRevision` " +
                        "ON `knowledge_relation_generations` (`sourceKnowledgeRevision`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_relation_edges` (" +
                        "`bookId` TEXT NOT NULL, `generation` TEXT NOT NULL, " +
                        "`relationId` TEXT NOT NULL, `subjectEntityId` TEXT NOT NULL, " +
                        "`predicateFamily` TEXT NOT NULL, `predicate` TEXT NOT NULL, " +
                        "`objectEntityId` TEXT NOT NULL, `knowledgeRevision` INTEGER NOT NULL, " +
                        "`promptVersion` INTEGER NOT NULL, `schemaVersion` INTEGER NOT NULL, " +
                        "`ruleVersion` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`bookId`, `generation`, `relationId`), " +
                        "FOREIGN KEY(`bookId`, `generation`) REFERENCES " +
                        "`knowledge_relation_generations`(`bookId`, `generation`) ON DELETE CASCADE)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_knowledge_relation_edges_bookId_predicate` " +
                        "ON `knowledge_relation_edges` (`bookId`, `predicate`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_relation_events` (" +
                        "`eventId` TEXT NOT NULL, `bookId` TEXT NOT NULL, " +
                        "`relationId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, " +
                        "`role` TEXT NOT NULL, `assertionSource` TEXT NOT NULL, " +
                        "`evidenceId` TEXT NOT NULL, `qualifier` TEXT, " +
                        "`sequence` INTEGER NOT NULL, `generation` TEXT NOT NULL, " +
                        "`knowledgeRevision` INTEGER NOT NULL, `promptVersion` INTEGER NOT NULL, " +
                        "`schemaVersion` INTEGER NOT NULL, `ruleVersion` TEXT NOT NULL, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`bookId`, `generation`, `eventId`), " +
                        "FOREIGN KEY(`bookId`, `generation`) REFERENCES " +
                        "`knowledge_relation_generations`(`bookId`, `generation`) ON DELETE CASCADE, " +
                        "FOREIGN KEY(`bookId`, `generation`, `relationId`) REFERENCES " +
                        "`knowledge_relation_edges`(`bookId`, `generation`, `relationId`) ON DELETE CASCADE)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_knowledge_relation_events_bookId_generation_relationId` " +
                        "ON `knowledge_relation_events` (`bookId`, `generation`, `relationId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_relation_events_visible` " +
                        "ON `knowledge_relation_events` " +
                        "(`bookId`, `generation`, `chapterIndex`, `sequence`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_knowledge_relation_events_evidenceId` " +
                        "ON `knowledge_relation_events` (`evidenceId`)",
                )
            }
        }

        /** v30：自动实体合并的可回滚谱系（只新增表，不改动既有数据）。 */
        val MIGRATION_29_30 = object : androidx.room.migration.Migration(29, 30) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `knowledge_entity_merge_provenance` (" +
                        "`mergeId` TEXT NOT NULL, `bookId` TEXT NOT NULL, " +
                        "`sourceEntityId` TEXT NOT NULL, `targetEntityId` TEXT NOT NULL, " +
                        "`triggeringAliasText` TEXT NOT NULL, `triggeringNormalizedAlias` TEXT NOT NULL, " +
                        "`triggeringEvidenceId` TEXT, `movedMentionIds` TEXT NOT NULL, " +
                        "`movedAliasIds` TEXT NOT NULL, `movedEventParticipants` TEXT NOT NULL, " +
                        "`sourceCanonicalSnapshot` TEXT NOT NULL, `targetCanonicalSnapshot` TEXT NOT NULL, " +
                        "`mergedAt` INTEGER NOT NULL, `reversedAt` INTEGER, " +
                        "PRIMARY KEY(`mergeId`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_knowledge_entity_merge_provenance_bookId` " +
                        "ON `knowledge_entity_merge_provenance` (`bookId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_knowledge_entity_merge_provenance_bookId_sourceEntityId` " +
                        "ON `knowledge_entity_merge_provenance` (`bookId`, `sourceEntityId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_knowledge_entity_merge_provenance_bookId_targetEntityId` " +
                        "ON `knowledge_entity_merge_provenance` (`bookId`, `targetEntityId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_knowledge_entity_merge_provenance_bookId_triggeringNormalizedAlias` " +
                        "ON `knowledge_entity_merge_provenance` (`bookId`, `triggeringNormalizedAlias`)",
                )
            }
        }

        // v31: offline vocab notebook (user-saved words from the dictionary lookup
        // feature). New table only, no existing data touched.
        val MIGRATION_30_31 = object : androidx.room.migration.Migration(30, 31) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `vocab_entries` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`word` TEXT NOT NULL, `kind` TEXT NOT NULL, `phonetic` TEXT NOT NULL, " +
                        "`pos` TEXT NOT NULL, `translation` TEXT NOT NULL, `bookId` TEXT NOT NULL, " +
                        "`bookTitle` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `tags` TEXT NOT NULL, " +
                        "`masteryLevel` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_vocab_entries_bookId` ON `vocab_entries` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_vocab_entries_word` ON `vocab_entries` (`word`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_vocab_entries_createdAt` ON `vocab_entries` (`createdAt`)")
            }
        }

        private fun androidx.sqlite.db.SupportSQLiteDatabase.addColumnIfMissing(
            table: String,
            column: String,
            definition: String,
        ) {
            var exists = false
            query("PRAGMA table_info(`$table`)").use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameIndex >= 0 && cursor.getString(nameIndex) == column) {
                        exists = true
                        break
                    }
                }
            }
            if (!exists) {
                execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $definition")
            }
        }
    }
}
