package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

/**
 * D6～D7 重新设计（阶段二）：句级译文缓存。
 *
 * 和旧（研究分支、未合并）实现的关键区别：
 * 1. [paragraphKey] 不再是「章节文件名 + 运行时 DOM 扫描序号 + 文本哈希」，而是
 *    [com.booknext.app.ui.reader.epub.BilingualAnchor] 定义的稳定段锚点
 *    （`<资源路径>#<段序号>`，来自解析原始资源字节，不是现场扫描 DOM）。
 * 2. 新增 [origin]：这张表里永远只允许写 [BilingualSentenceOrigin.EXPLICIT_SENTENCE]，
 *    即模型确实按句返回、编号和数量都对得上的结果。**不存在、也不允许存在「按比例硬拆」
 *    的猜测结果**——句数对不上时，上层（翻译流程改造，阶段三）只能重试或把这一句标记
 *    为待处理，绝不写进这张表。这张表和段级表（[BilingualTranslationEntity]）是两套完全
 *    独立的数据，任何代码都不应该把段级整段译文写进这张表、或把这张表的若干行拼成一段
 *    写进段级表。
 *
 * 请优先通过 [BilingualSentenceTranslationEntity.explicit] 构造实例，不要直接调用
 * data class 的主构造函数设置 [origin]。
 */
@Entity(
    tableName = "bilingual_sentence_translations",
    primaryKeys = [
        "bookId", "chapter", "paragraphKey", "sentenceIndex", "targetLang",
        "engine", "model", "promptVersion", "glossaryVersion",
    ],
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "chapter"]),
        Index(value = ["bookId", "paragraphKey"]),
    ],
)
data class BilingualSentenceTranslationEntity(
    val bookId: String,
    val chapter: String,
    /** 稳定段锚点，见 [com.booknext.app.ui.reader.epub.BilingualAnchor.paragraph] */
    val paragraphKey: String,
    /** 段内第几句（从 0 开始），和 [paragraphKey] 合起来等价于一个句锚点 */
    val sentenceIndex: Int,
    val sourceHash: String,
    val sourceText: String,
    val targetLang: String,
    val engine: String,
    val model: String,
    val promptVersion: Int,
    val glossaryVersion: Int,
    val translation: String,
    /** 只能是 [BilingualSentenceOrigin.EXPLICIT_SENTENCE]；不要手填其他值 */
    val origin: String = BilingualSentenceOrigin.EXPLICIT_SENTENCE,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        /**
         * 唯一推荐的构造方式：强制 origin 为「显式逐句」，防止调用方不小心写入猜测结果。
         * 如果以后真的需要记录「这句暂时没有、用的是别的东西顶替」，应该新增一个明确的
         * origin 取值并在这里新增对应工厂函数，而不是放开这张表随便写。
         */
        fun explicit(
            bookId: String,
            chapter: String,
            paragraphKey: String,
            sentenceIndex: Int,
            sourceHash: String,
            sourceText: String,
            targetLang: String,
            engine: String,
            model: String,
            promptVersion: Int,
            glossaryVersion: Int,
            translation: String,
            updatedAt: Long = System.currentTimeMillis(),
        ): BilingualSentenceTranslationEntity = BilingualSentenceTranslationEntity(
            bookId = bookId,
            chapter = chapter,
            paragraphKey = paragraphKey,
            sentenceIndex = sentenceIndex,
            sourceHash = sourceHash,
            sourceText = sourceText,
            targetLang = targetLang,
            engine = engine,
            model = model,
            promptVersion = promptVersion,
            glossaryVersion = glossaryVersion,
            translation = translation,
            origin = BilingualSentenceOrigin.EXPLICIT_SENTENCE,
            updatedAt = updatedAt,
        )
    }
}

/**
 * [BilingualSentenceTranslationEntity.origin] 允许的取值。
 * 目前只有一个：句级表只存「真的核对过编号和数量」的结果，没有「整段回退」这个选项——
 * 回退是段级表（origin 概念上永远是 explicit，省略不存）的事，两边绝不混用。
 */
object BilingualSentenceOrigin {
    const val EXPLICIT_SENTENCE = "explicit_sentence"
}

/** 这张表对应的 DDL，供迁移脚本和单元测试共用，避免 SQL 文本在两处各写一份、容易对不上。 */
object BilingualSentenceSchema {
    const val CREATE_TABLE =
        "CREATE TABLE IF NOT EXISTS `bilingual_sentence_translations` (" +
            "`bookId` TEXT NOT NULL, `chapter` TEXT NOT NULL, `paragraphKey` TEXT NOT NULL, " +
            "`sentenceIndex` INTEGER NOT NULL, `sourceHash` TEXT NOT NULL, `sourceText` TEXT NOT NULL, " +
            "`targetLang` TEXT NOT NULL, `engine` TEXT NOT NULL, `model` TEXT NOT NULL, " +
            "`promptVersion` INTEGER NOT NULL, `glossaryVersion` INTEGER NOT NULL, " +
            "`translation` TEXT NOT NULL, `origin` TEXT NOT NULL DEFAULT 'explicit_sentence', " +
            "`updatedAt` INTEGER NOT NULL, " +
            "PRIMARY KEY(`bookId`,`chapter`,`paragraphKey`,`sentenceIndex`,`targetLang`,`engine`,`model`,`promptVersion`,`glossaryVersion`))"

    val CREATE_INDICES = listOf(
        "CREATE INDEX IF NOT EXISTS `index_bilingual_sentence_translations_bookId` ON `bilingual_sentence_translations` (`bookId`)",
        "CREATE INDEX IF NOT EXISTS `index_bilingual_sentence_translations_bookId_chapter` " +
            "ON `bilingual_sentence_translations` (`bookId`, `chapter`)",
        "CREATE INDEX IF NOT EXISTS `index_bilingual_sentence_translations_bookId_paragraphKey` " +
            "ON `bilingual_sentence_translations` (`bookId`, `paragraphKey`)",
    )
}

@Dao
interface BilingualSentenceTranslationDao {
    @Upsert
    suspend fun putAll(rows: List<BilingualSentenceTranslationEntity>)

    @Query(
        "SELECT * FROM bilingual_sentence_translations WHERE bookId=:bookId AND chapter=:chapter " +
            "ORDER BY paragraphKey, sentenceIndex",
    )
    suspend fun forChapter(bookId: String, chapter: String): List<BilingualSentenceTranslationEntity>

    @Query(
        "SELECT * FROM bilingual_sentence_translations WHERE bookId=:bookId AND chapter=:chapter " +
            "AND paragraphKey=:paragraphKey AND targetLang=:targetLang AND engine=:engine " +
            "AND model=:model AND promptVersion=:promptVersion AND glossaryVersion=:glossaryVersion " +
            "ORDER BY sentenceIndex",
    )
    suspend fun forParagraph(
        bookId: String,
        chapter: String,
        paragraphKey: String,
        targetLang: String,
        engine: String,
        model: String,
        promptVersion: Int,
        glossaryVersion: Int,
    ): List<BilingualSentenceTranslationEntity>

    @Query("SELECT COUNT(*) FROM bilingual_sentence_translations WHERE bookId=:bookId")
    suspend fun countForBook(bookId: String): Int

    @Query("DELETE FROM bilingual_sentence_translations WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)

    @Query("DELETE FROM bilingual_sentence_translations WHERE bookId=:bookId AND chapter=:chapter")
    suspend fun clearChapter(bookId: String, chapter: String)
}
