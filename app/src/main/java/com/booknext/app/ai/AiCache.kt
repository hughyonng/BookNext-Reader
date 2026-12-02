package com.booknext.app.ai

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** AI 结果缓存（数据库 v5 新表 ai_cache）：同样的内容再点一次直接显示，不重复花额度 */
@Entity(tableName = "ai_cache")
data class AiCacheEntity(
    @PrimaryKey val cacheKey: String,
    /** lookup / translate / explain */
    val kind: String,
    val value: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Dao
interface AiCacheDao {
    @Query("SELECT * FROM ai_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun get(key: String): AiCacheEntity?

    @Upsert
    suspend fun put(e: AiCacheEntity)

    @Query("DELETE FROM ai_cache WHERE cacheKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM ai_cache WHERE kind = :kind")
    suspend fun clearKind(kind: String)

    @Query("DELETE FROM ai_cache")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM ai_cache")
    suspend fun count(): Int

    /** 只留最新的 [keep] 条 */
    @Query("DELETE FROM ai_cache WHERE cacheKey NOT IN (SELECT cacheKey FROM ai_cache ORDER BY createdAt DESC LIMIT :keep)")
    suspend fun trim(keep: Int)
}

object AiCacheKeys {
    /**
     * 缓存键 = 「选中文字 + 模式 + 目标语言 + 模型（或引擎）+ 提示词版本」的 SHA-256（A6：加了提示词版本，
     * 以后改提示词措辞就在 [PromptVersions] 里自增对应版本号，旧缓存自动不命中，不用再靠改 kind 字符串）。
     * 文字先去掉首尾空白、把连续空白合成一个，避免多选一个空格就算不同内容。
     */
    fun of(kind: String, text: String, target: String, model: String, promptVersion: Int = 1): String {
        val norm = text.trim().replace(Regex("\\s+"), " ")
        val raw = listOf(kind, target, model.trim(), promptVersion.toString(), norm).joinToString("\u0001")
        val d = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }
}

@Singleton
class AiCache @Inject constructor(private val dao: AiCacheDao) {
    suspend fun get(key: String): String? = dao.get(key)?.value
    suspend fun put(key: String, kind: String, value: String) {
        if (value.isBlank()) return
        dao.put(AiCacheEntity(key, kind, value))
        if (dao.count() > 600) dao.trim(500)
    }
    suspend fun remove(key: String) = dao.delete(key)
    suspend fun clearKind(kind: String) = dao.clearKind(kind)
    suspend fun clear() = dao.clear()
    suspend fun count(): Int = dao.count()
}
