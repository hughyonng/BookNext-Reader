package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/**
 * B4 新增：逐章人物记录表——一行是「某一章里模型抽到的某个人物名字 + 这一章给他的备注」。
 *
 * 这是 17.12.3 B4"人物关系表不再让模型一步到位画表，模型只管逐章抽取，画表交给程序"的落地：
 * 这张表只如实落 B2 抽取出来的原始记录（一人一章一行），真正跨章节的合并、按出场次数排序、
 * 别名提示全部是 [com.booknext.app.ai.CharacterMerger] 的纯函数逻辑，不在这张表里做。
 *
 * 同一章同一个名字的多条备注，在存库前（[com.booknext.app.ai.CharacterMerger.mergeWithinChapter]）
 * 已经合并成一条，所以这里主键只需要 `bookId`+`chapterIndex`+`name`，不需要再加序号。
 */
@Entity(
    tableName = "chapter_characters",
    primaryKeys = ["bookId", "chapterIndex", "name"],
    indices = [Index("bookId"), Index(value = ["bookId", "name"])],
)
data class ChapterCharacterEntity(
    val bookId: String,
    val chapterIndex: Int,
    val name: String,
    val note: String = "",
)

object ChapterCharacterSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `chapter_characters` (" +
            "`bookId` TEXT NOT NULL, `chapterIndex` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
            "`note` TEXT NOT NULL DEFAULT '', " +
            "PRIMARY KEY(`bookId`,`chapterIndex`,`name`))"

    const val CREATE_INDEX_BOOK =
        "CREATE INDEX IF NOT EXISTS `index_chapter_characters_bookId` ON `chapter_characters` (`bookId`)"

    const val CREATE_INDEX_BOOK_NAME =
        "CREATE INDEX IF NOT EXISTS `index_chapter_characters_bookId_name` ON `chapter_characters` (`bookId`, `name`)"
}

@Dao
interface ChapterCharacterDao {
    @Query("DELETE FROM chapter_characters WHERE bookId=:bookId AND chapterIndex=:chapterIndex")
    suspend fun clearChapter(bookId: String, chapterIndex: Int)

    @Upsert
    suspend fun upsertAll(rows: List<ChapterCharacterEntity>)

    /**
     * 整章替换：这一章的旧记录全删，换成这次抽到的——不能只用 upsert，否则模型这次没认到
     * 某个人时，旧的那条记录会一直错误地留着（人物其实没在这一章出现，但库里还显示出现了）。
     */
    @Transaction
    suspend fun replaceChapter(bookId: String, chapterIndex: Int, rows: List<ChapterCharacterEntity>) {
        clearChapter(bookId, chapterIndex)
        if (rows.isNotEmpty()) upsertAll(rows)
    }

    @Query("SELECT * FROM chapter_characters WHERE bookId=:bookId ORDER BY chapterIndex")
    suspend fun forBook(bookId: String): List<ChapterCharacterEntity>

    /** 防剧透用：只要已读到的章节（<=chapter）里出现过的人物记录 */
    @Query("SELECT * FROM chapter_characters WHERE bookId=:bookId AND chapterIndex<=:uptoChapter ORDER BY chapterIndex")
    suspend fun forBookUpTo(bookId: String, uptoChapter: Int): List<ChapterCharacterEntity>

    @Query("DELETE FROM chapter_characters WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
