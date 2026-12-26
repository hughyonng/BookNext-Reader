package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * 生词本：用户收藏的生词（英文单词或汉语生僻字/成语）。
 * 独立于知识库/实体体系，不和 CanonicalEntity 等表关联——这是读者自己的学习记录，
 * 不是书里出现的人物/地点实体。
 */
@Entity(
    tableName = "vocab_entries",
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["word"]),
        Index(value = ["createdAt"]),
    ],
)
data class VocabEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 原文词形（保留大小写，英文查词用小写去重，这里存用户点的原样） */
    val word: String,
    /** "en"（英文单词）或 "cn_char"（汉语单字）或 "cn_idiom"（成语/短语） */
    val kind: String,
    /** 音标（英文）或拼音（汉语），没有则空 */
    val phonetic: String,
    /** 词性或部首信息（展示用，格式因 kind 而异） */
    val pos: String,
    /** 释义（词典原文，不做二次加工） */
    val translation: String,
    /** 来源书籍 id，便于按书筛选和在生词详情里做"这本书里的其他例句" */
    val bookId: String,
    val bookTitle: String,
    /** 收藏时所在章节下标（0-based），用于定位例句检索范围（不强制，-1 表示未知） */
    val chapterIndex: Int,
    /** 收藏时命中的分级标记（空格分隔，如 "cet4 cet6"，没有则空） */
    val tags: String,
    /** 掌握度：0=未标记，1=生疏，2=熟悉（简单三档，供生词本筛选用） */
    val masteryLevel: Int = 0,
    val createdAt: Long,
)

@Dao
interface VocabEntryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: VocabEntryEntity): Long

    @Query("SELECT * FROM vocab_entries ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<VocabEntryEntity>>

    @Query("SELECT * FROM vocab_entries WHERE bookId = :bookId ORDER BY createdAt DESC")
    fun observeForBook(bookId: String): Flow<List<VocabEntryEntity>>

    @Query("SELECT * FROM vocab_entries WHERE word = :word AND bookId = :bookId LIMIT 1")
    suspend fun findByWordInBook(word: String, bookId: String): VocabEntryEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM vocab_entries WHERE word = :word AND bookId = :bookId)")
    suspend fun existsInBook(word: String, bookId: String): Boolean

    @Query("DELETE FROM vocab_entries WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE vocab_entries SET masteryLevel = :level WHERE id = :id")
    suspend fun setMastery(id: Long, level: Int)

    @Query("SELECT COUNT(*) FROM vocab_entries")
    suspend fun count(): Int
}
