package com.booknext.app.dictionary

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.booknext.app.offline.DictionaryAssetManager
import com.booknext.app.offline.DictionaryAssets
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 英汉词典的一条结果 */
data class EnglishDictEntry(
    val word: String,
    val phonetic: String,
    val pos: String,
    val translation: String,
    val tags: Set<String>,
)

/** 汉语单字字典的一条结果 */
data class ChineseCharEntry(
    val word: String,
    val pinyin: String,
    val radicals: String,
    val strokes: Int,
    val explanation: String,
)

/** 成语词典的一条结果 */
data class ChineseIdiomEntry(
    val word: String,
    val pinyin: String,
    val explanation: String,
    val derivation: String,
    val example: String,
)

/**
 * 英文单词的分级标记（用于分级显色、生词本筛选）。tag 字符串来自 ECDICT 原生标记
 * （zk/gk/cet4/cet6/ielts/toefl/gre）加上本项目补充的 tem8（专八，ECDICT 本身没有）。
 */
enum class VocabTier(val tag: String, val label: String) {
    ZK("zk", "中考"),
    GK("gk", "高考"),
    CET4("cet4", "四级"),
    CET6("cet6", "六级"),
    TEM8("tem8", "专八"),
    IELTS("ielts", "雅思"),
    TOEFL("toefl", "托福"),
    GRE("gre", "GRE"),
    ;

    companion object {
        /** 纯函数：解析 dict_en.tag 这种空格分隔的标记字符串，命中哪几个等级。 */
        fun fromTags(tagString: String): Set<VocabTier> {
            if (tagString.isBlank()) return emptySet()
            val parts = tagString.trim().split(Regex("\\s+")).toSet()
            return entries.filter { it.tag in parts }.toSet()
        }
    }
}

/**
 * 查询已下载的离线词典 SQLite 文件：英汉词典 + 汉语单字 + 成语（见
 * tools/build_dictionary.py）。只读，独立连接，不是 Room 主数据库的一部分——词典数据体积
 * 不小而且是独立下载的可选内容，没必要塞进主库的迁移链。
 *
 * 词典还没下载好时所有查询都返回 null/空，不抛异常；调用方按 [isAvailable] 决定要不要
 * 提示用户去"设置 → AI 助手 → 翻译"下载。
 */
@Singleton
class DictionaryLookup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val assetManager: DictionaryAssetManager,
) {
    @Volatile private var cached: SQLiteDatabase? = null

    val isAvailable: Boolean get() = assetManager.isReady(DictionaryAssets.FULL)

    private fun db(): SQLiteDatabase? {
        if (!isAvailable) return null
        cached?.let { if (it.isOpen) return it }
        synchronized(this) {
            cached?.let { if (it.isOpen) return it }
            val file = assetManager.modelFile(DictionaryAssets.FULL)
            return runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            }.onSuccess { cached = it }.getOrNull()
        }
    }

    /** 查一个英文单词（大小写不敏感，精确匹配）。 */
    suspend fun lookupEnglish(word: String): EnglishDictEntry? = withContext(Dispatchers.IO) {
        val d = db() ?: return@withContext null
        val clean = word.trim()
        if (clean.isEmpty()) return@withContext null
        d.rawQuery(
            "SELECT word, phonetic, pos, translation, tag FROM dict_en WHERE word = ? COLLATE NOCASE LIMIT 1",
            arrayOf(clean),
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            EnglishDictEntry(
                word = c.getString(0),
                phonetic = c.getString(1) ?: "",
                pos = c.getString(2) ?: "",
                translation = c.getString(3) ?: "",
                tags = (c.getString(4) ?: "").split(Regex("\\s+")).filter { it.isNotBlank() }.toSet(),
            )
        }
    }

    /** 查一个汉字（生僻字）。 */
    suspend fun lookupChineseChar(ch: String): ChineseCharEntry? = withContext(Dispatchers.IO) {
        val d = db() ?: return@withContext null
        val clean = ch.trim()
        if (clean.isEmpty()) return@withContext null
        d.rawQuery(
            "SELECT word, pinyin, radicals, strokes, explanation FROM dict_cn_char WHERE word = ? LIMIT 1",
            arrayOf(clean),
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            ChineseCharEntry(
                word = c.getString(0),
                pinyin = c.getString(1) ?: "",
                radicals = c.getString(2) ?: "",
                strokes = c.getInt(3),
                explanation = c.getString(4) ?: "",
            )
        }
    }

    /** 查一个成语/短语。 */
    suspend fun lookupIdiom(phrase: String): ChineseIdiomEntry? = withContext(Dispatchers.IO) {
        val d = db() ?: return@withContext null
        val clean = phrase.trim()
        if (clean.isEmpty()) return@withContext null
        d.rawQuery(
            "SELECT word, pinyin, explanation, derivation, example FROM dict_cn_idiom WHERE word = ? LIMIT 1",
            arrayOf(clean),
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            ChineseIdiomEntry(
                word = c.getString(0),
                pinyin = c.getString(1) ?: "",
                explanation = c.getString(2) ?: "",
                derivation = c.getString(3) ?: "",
                example = c.getString(4) ?: "",
            )
        }
    }

    /**
     * 批量取一组英文单词各自命中的分级标记（分级显色渲染用，一屏文字一次查完，不逐词查）。
     * SQLite 单条语句的变量个数有上限，按 400 个一批分批查询。
     */
    suspend fun tiersFor(words: Collection<String>): Map<String, Set<VocabTier>> = withContext(Dispatchers.IO) {
        val d = db() ?: return@withContext emptyMap()
        val distinct = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (distinct.isEmpty()) return@withContext emptyMap()
        val result = HashMap<String, Set<VocabTier>>()
        distinct.chunked(400).forEach { batch ->
            val placeholders = batch.joinToString(",") { "?" }
            d.rawQuery(
                "SELECT word, tag FROM dict_en WHERE word IN ($placeholders) COLLATE NOCASE",
                batch.toTypedArray(),
            ).use { c ->
                while (c.moveToNext()) {
                    val w = c.getString(0)?.lowercase() ?: continue
                    val tiers = VocabTier.fromTags(c.getString(1) ?: "")
                    if (tiers.isNotEmpty()) result[w] = tiers
                }
            }
        }
        result
    }

    fun close() {
        synchronized(this) {
            cached?.close()
            cached = null
        }
    }
}
