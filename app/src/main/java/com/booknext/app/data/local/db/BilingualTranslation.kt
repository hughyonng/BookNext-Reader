package com.booknext.app.data.local.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

/**
 * C3：段落译文持久缓存。原文哈希、目标语言、引擎、模型、提示词版本、术语表版本共同决定一条译文；
 * 任一变化都会生成新键，旧译文保留但不会被继续使用。
 */
@Entity(
    tableName = "bilingual_translations",
    primaryKeys = ["bookId", "chapter", "paragraphKey", "targetLang", "engine", "model", "promptVersion", "glossaryVersion"],
    indices = [Index("bookId"), Index(value = ["bookId", "chapter"])],
)
data class BilingualTranslationEntity(
    val bookId: String,
    val chapter: String,
    val paragraphKey: String,
    val sourceHash: String,
    val targetLang: String,
    val engine: String,
    val model: String,
    val promptVersion: Int,
    val glossaryVersion: Int,
    /** 翻译时的原文，导出双语稿时使用；旧版本缓存可能为空 */
    val sourceText: String = "",
    val translation: String,
    /** done / failed；目前成功结果写 done，失败只显示在当前会话 */
    val status: String = "done",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Dao
interface BilingualTranslationDao {
    @Query(
        "SELECT * FROM bilingual_translations WHERE bookId=:bookId AND chapter=:chapter AND paragraphKey=:paragraphKey " +
            "AND targetLang=:targetLang AND engine=:engine AND model=:model AND promptVersion=:promptVersion " +
            "AND glossaryVersion=:glossaryVersion AND status='done' LIMIT 1",
    )
    suspend fun get(
        bookId: String,
        chapter: String,
        paragraphKey: String,
        targetLang: String,
        engine: String,
        model: String,
        promptVersion: Int,
        glossaryVersion: Int,
    ): BilingualTranslationEntity?

    @Upsert
    suspend fun put(e: BilingualTranslationEntity)

    @Query(
        "SELECT * FROM bilingual_translations WHERE bookId=:bookId AND chapter=:chapter AND status='done' " +
            "ORDER BY paragraphKey",
    )
    suspend fun doneForChapter(bookId: String, chapter: String): List<BilingualTranslationEntity>

    @Query(
        "SELECT * FROM bilingual_translations WHERE bookId=:bookId AND status='done' " +
            "ORDER BY chapter, paragraphKey",
    )
    suspend fun doneForBook(bookId: String): List<BilingualTranslationEntity>

    @Query("SELECT COUNT(*) FROM bilingual_translations WHERE bookId=:bookId AND status='done'")
    suspend fun countForBook(bookId: String): Int

    @Query("SELECT COUNT(*) FROM bilingual_translations WHERE bookId=:bookId AND status!='done'")
    suspend fun countUnusable(bookId: String): Int

    @Query("DELETE FROM bilingual_translations WHERE bookId=:bookId AND status!='done'")
    suspend fun clearUnusable(bookId: String)

    // 清理“本章缓存”专用：严格只删 bookId+chapter 两个条件都匹配的行，不碰同一本书的其他章节、也不碰其他书。
    @Query("DELETE FROM bilingual_translations WHERE bookId=:bookId AND chapter=:chapter")
    suspend fun clearChapter(bookId: String, chapter: String)

    @Query(
        "UPDATE bilingual_translations SET status='expired', updatedAt=:now " +
            "WHERE bookId=:bookId AND status='done' " +
            "AND (promptVersion!=:promptVersion OR glossaryVersion!=:glossaryVersion)",
    )
    suspend fun expireOldVersions(bookId: String, promptVersion: Int, glossaryVersion: Int, now: Long)

    @Query("DELETE FROM bilingual_translations WHERE bookId=:bookId")
    suspend fun clearBook(bookId: String)
}
