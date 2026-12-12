package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/**
 * B6/B10 复核修复新增：每一章「知识库抽取」真正完成到什么程度的状态表——之前调度器只看
 * `chapter_summaries` 有没有一行就当作"这一章完成"，这带来两个具体问题：
 * 1. 摘要有了但人物抽取那一次漏输出了 CHARS 行，程序没法区分"这一章真的没人物"还是"模型漏写"，
 *    旧的人物记录可能被 [com.booknext.app.data.repository.ChapterKnowledgeRepository.saveExtraction]
 *    误判为"这次抽到空列表"而静默清空；
 * 2. 单章失败后没有持久化记录，重启应用或重进阅读页就彻底丢失"失败过"这件事，没法限制重试次数、
 *    没法在界面上单独标出"第 N 章失败，已跳过"。
 *
 * 这张表按 `promptVersion`/`schemaVersion` 区分版本——以后改了抽取提示词或行格式，旧记录的版本号
 * 对不上，调度器就不会把它当成"已完成"直接跳过，而是重新抽取。
 */
@Entity(
    tableName = "chapter_knowledge_status",
    primaryKeys = ["bookId", "chapterIndex"],
    indices = [Index("bookId")],
)
data class ChapterKnowledgeStatusEntity(
    val bookId: String,
    val chapterIndex: Int,
    val promptVersion: Int,
    val schemaVersion: Int,
    val model: String,
    /** [ChapterKnowledgeStatus] 里的常量之一 */
    val summaryStatus: String,
    /** 同上；人物和摘要分开记，因为一次抽取可能摘要写出来了、人物那部分却出了问题 */
    val characterStatus: String,
    /** 这一章已经尝试过几次（用于封顶重试次数，不无限重来） */
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val updatedAt: Long = 0L,
    val eventStatus: String = ChapterKnowledgeStatus.LEGACY_UNKNOWN,
)

/** [ChapterKnowledgeStatusEntity.summaryStatus]/[ChapterKnowledgeStatusEntity.characterStatus] 的取值 */
object ChapterKnowledgeStatus {
    /** 还没抽取过，或者上次失败了还没重试完 */
    const val PENDING = "pending"
    /** 正常抽到了内容，已经落库 */
    const val DONE = "done"
    /** 模型明确表示这一章没有人物（提示词里要求写"CHARS: 无"，不是漏写）——只有这种才允许真的清空旧记录 */
    const val EMPTY_CONFIRMED = "empty_confirmed"
    /** 这次没拿到有效结果（调用失败，或者看起来像漏写格式）——不覆盖旧数据，等重试 */
    const val FAILED = "failed"
    /** 旧版本没有逐章事件完成度；只有零事件章节会被定向补抽。 */
    const val LEGACY_UNKNOWN = "legacy_unknown"
}

object ChapterKnowledgeStatusSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `chapter_knowledge_status` (" +
            "`bookId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, " +
            "`promptVersion` INTEGER NOT NULL, `schemaVersion` INTEGER NOT NULL, `model` TEXT NOT NULL, " +
            "`summaryStatus` TEXT NOT NULL, `characterStatus` TEXT NOT NULL, " +
            "`attemptCount` INTEGER NOT NULL DEFAULT 0, `lastError` TEXT, `updatedAt` INTEGER NOT NULL DEFAULT 0, " +
            "PRIMARY KEY(`bookId`,`chapterIndex`))"

    const val CREATE_INDEX_BOOK =
        "CREATE INDEX IF NOT EXISTS `index_chapter_knowledge_status_bookId` ON `chapter_knowledge_status` (`bookId`)"
}

@Dao
interface ChapterKnowledgeStatusDao {
    @Upsert
    suspend fun upsertAll(rows: List<ChapterKnowledgeStatusEntity>)

    @Query("SELECT * FROM chapter_knowledge_status WHERE bookId=:bookId ORDER BY chapterIndex")
    suspend fun forBook(bookId: String): List<ChapterKnowledgeStatusEntity>

    @Query("SELECT * FROM chapter_knowledge_status WHERE bookId=:bookId AND chapterIndex=:chapterIndex LIMIT 1")
    suspend fun forChapter(bookId: String, chapterIndex: Int): ChapterKnowledgeStatusEntity?

    @Query(
        "SELECT DISTINCT s.chapterIndex FROM chapter_knowledge_status s " +
            "WHERE s.bookId=:bookId AND s.summaryStatus='done' " +
            "AND s.eventStatus IN ('legacy_unknown','failed') " +
            "AND NOT EXISTS (" +
            "SELECT 1 FROM event_sources e WHERE e.bookId=s.bookId AND e.chapterIndex=s.chapterIndex" +
            ")",
    )
    suspend fun zeroEventChaptersNeedingConfirmation(bookId: String): List<Int>

    @Query("DELETE FROM chapter_knowledge_status WHERE bookId=:bookId AND chapterIndex=:chapterIndex")
    suspend fun clearChapter(bookId: String, chapterIndex: Int)

    @Query("DELETE FROM chapter_knowledge_status WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}

/**
 * B10 复核修复新增：每本书一个单调递增的"知识库修订号"——每次任意一章的摘要/人物被真正写入
 * （不是失败）就加一。工具结果的缓存键带上这个号，知识库从 20 章长到 200 章、或者某一章的人物
 * 记录被重新抽取覆盖后，旧缓存会因为修订号变了而自动不命中，不需要用户手动点"重新生成"。
 * 之前用 `doneChapters`（完成的章节数）做这件事不够——同一章被重新抽取覆盖时数量不变，但内容已经变了。
 */
@Entity(tableName = "book_knowledge_revision", primaryKeys = ["bookId"])
data class BookKnowledgeRevisionEntity(
    val bookId: String,
    val revision: Long = 0L,
)

object BookKnowledgeRevisionSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `book_knowledge_revision` (" +
            "`bookId` TEXT NOT NULL, `revision` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`bookId`))"
}

@Dao
interface BookKnowledgeRevisionDao {
    @Query("SELECT revision FROM book_knowledge_revision WHERE bookId=:bookId")
    suspend fun revisionFor(bookId: String): Long?

    @Query("INSERT OR REPLACE INTO book_knowledge_revision (bookId, revision) VALUES (:bookId, :revision)")
    suspend fun setRevision(bookId: String, revision: Long)

    /** 原子地加一；分两步做（不依赖 SQLite UPSERT ... ON CONFLICT DO UPDATE 的版本支持），用事务保证一致性 */
    @Transaction
    suspend fun bump(bookId: String) {
        val cur = revisionFor(bookId) ?: 0L
        setRevision(bookId, cur + 1)
    }

    @Query("DELETE FROM book_knowledge_revision WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
