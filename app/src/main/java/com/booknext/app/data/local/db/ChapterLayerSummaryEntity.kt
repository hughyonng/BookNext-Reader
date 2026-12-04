package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

/**
 * B5 新增：分层摘要表——一行是某本书某一层（连续若干章）的综合摘要（RAPTOR 式分层摘要，由
 * [com.booknext.app.ai.LayerSummarizer] 把这一层范围内的逐章摘要综合改写而成，不是模型直接读原文）。
 *
 * [layerIndex] 是层序号（从 0 开始，第几层），和 [startChapter]/[endChapter]（都含端点，章节序号沿用
 * 全 app 统一的"第几章"定义，见 [ChapterEntity] 的注释）配合：按书查询时用 layerIndex 排序展示顺序，
 * 按阅读进度过滤（防剧透）时用 endChapter 跟已读到的章节比较——一层只要有一章还没读到，这一层就不该
 * 被用在"前情提要"等场景（哪怕这层早就生成好了）。
 */
@Entity(
    tableName = "chapter_layer_summaries",
    primaryKeys = ["bookId", "layerIndex"],
    indices = [Index("bookId")],
)
data class ChapterLayerSummaryEntity(
    val bookId: String,
    val layerIndex: Int,
    val startChapter: Int,
    val endChapter: Int,
    val summary: String,
    /** 生成这条分层摘要用的模型标签；换模型重新生成时能看出区别，不强制失效旧数据 */
    val model: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

/** 建表 DDL，供迁移脚本和单元测试共用，避免 SQL 文本两处各写一份、容易对不上（同 [ChapterSchema] 的做法）。 */
object ChapterLayerSummarySchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `chapter_layer_summaries` (" +
            "`bookId` TEXT NOT NULL, `layerIndex` INTEGER NOT NULL, `startChapter` INTEGER NOT NULL, " +
            "`endChapter` INTEGER NOT NULL, `summary` TEXT NOT NULL, `model` TEXT NOT NULL DEFAULT '', " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`,`layerIndex`))"

    const val CREATE_INDEX =
        "CREATE INDEX IF NOT EXISTS `index_chapter_layer_summaries_bookId` ON `chapter_layer_summaries` (`bookId`)"
}

@Dao
interface ChapterLayerSummaryDao {
    /** 同一层再存一次是覆盖（按 bookId+layerIndex），不会重复堆积 */
    @Upsert
    suspend fun upsertAll(rows: List<ChapterLayerSummaryEntity>)

    @Query("SELECT * FROM chapter_layer_summaries WHERE bookId=:bookId ORDER BY layerIndex")
    suspend fun forBook(bookId: String): List<ChapterLayerSummaryEntity>

    /** 防剧透：只要这一层整层都在已读范围内（endChapter<=uptoChapter）才返回，哪怕这层早就生成好了 */
    @Query("SELECT * FROM chapter_layer_summaries WHERE bookId=:bookId AND endChapter<=:uptoChapter ORDER BY layerIndex")
    suspend fun forBookUpTo(bookId: String, uptoChapter: Int): List<ChapterLayerSummaryEntity>

    /** 已经生成过的层序号，给调度方判断哪些层还没建过用 */
    @Query("SELECT layerIndex FROM chapter_layer_summaries WHERE bookId=:bookId")
    suspend fun layerIndicesFor(bookId: String): List<Int>

    @Query("DELETE FROM chapter_layer_summaries WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
