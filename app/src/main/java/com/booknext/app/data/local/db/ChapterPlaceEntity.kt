package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/**
 * B8 新增：逐章地点记录表——一行是「某一章里模型抽到的某个地点名」。
 *
 * 和 [ChapterCharacterEntity] 同样的范式（B2 抽取、B4 落库这里只管存取，不做跨章节合并）；
 * B2 的 PLACES 行一直有抽取，只是之前（B4）没有持久化——B8 防剧透加强需要「地点首次出场章节」
 * 来判断 AI 回答是否提到了用户还没读到的地名，所以这里补上。地点没有备注/别名逻辑（不需要
 * [com.booknext.app.ai.CharacterMerger] 那么复杂的身份变化/称谓剥离），合并逻辑用更轻的
 * [com.booknext.app.ai.CharacterMerger.mergeNames]。
 */
@Entity(
    tableName = "chapter_places",
    primaryKeys = ["bookId", "chapterIndex", "name"],
    indices = [Index("bookId"), Index(value = ["bookId", "name"])],
)
data class ChapterPlaceEntity(
    val bookId: String,
    val chapterIndex: Int,
    val name: String,
)

object ChapterPlaceSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `chapter_places` (" +
            "`bookId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
            "PRIMARY KEY(`bookId`,`chapterIndex`,`name`))"

    const val CREATE_INDEX_BOOK =
        "CREATE INDEX IF NOT EXISTS `index_chapter_places_bookId` ON `chapter_places` (`bookId`)"

    const val CREATE_INDEX_BOOK_NAME =
        "CREATE INDEX IF NOT EXISTS `index_chapter_places_bookId_name` ON `chapter_places` (`bookId`, `name`)"
}

@Dao
interface ChapterPlaceDao {
    @Query("DELETE FROM chapter_places WHERE bookId=:bookId AND chapterIndex=:chapterIndex")
    suspend fun clearChapter(bookId: String, chapterIndex: Int)

    @Upsert
    suspend fun upsertAll(rows: List<ChapterPlaceEntity>)

    /** 整章替换：这一章的旧记录全删，换成这次抽到的——和 [ChapterCharacterDao.replaceChapter] 同样的理由 */
    @Transaction
    suspend fun replaceChapter(bookId: String, chapterIndex: Int, rows: List<ChapterPlaceEntity>) {
        clearChapter(bookId, chapterIndex)
        if (rows.isNotEmpty()) upsertAll(rows)
    }

    @Query("SELECT * FROM chapter_places WHERE bookId=:bookId ORDER BY chapterIndex")
    suspend fun forBook(bookId: String): List<ChapterPlaceEntity>

    @Query("DELETE FROM chapter_places WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
