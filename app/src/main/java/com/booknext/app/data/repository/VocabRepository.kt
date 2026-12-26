package com.booknext.app.data.repository

import com.booknext.app.data.local.db.VocabEntryDao
import com.booknext.app.data.local.db.VocabEntryEntity
import com.booknext.app.dictionary.ChineseCharEntry
import com.booknext.app.dictionary.ChineseIdiomEntry
import com.booknext.app.dictionary.EnglishDictEntry
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** 生词本的"种类"：对应 [VocabEntryEntity.kind] 的取值，避免到处写字符串字面量。 */
object VocabKind {
    const val ENGLISH = "en"
    const val CHINESE_CHAR = "cn_char"
    const val CHINESE_IDIOM = "cn_idiom"
}

/**
 * 生词本的读写入口：收藏一个查到的词条、按书筛选、改掌握度、删除。
 * 不直接依赖 [com.booknext.app.dictionary.DictionaryLookup]——收藏时把当时查到的释义原样存一份快照，
 * 即使以后词典数据升级或删除，生词本里的记录也不受影响。
 */
@Singleton
class VocabRepository @Inject constructor(
    private val dao: VocabEntryDao,
) {
    fun observeAll(): Flow<List<VocabEntryEntity>> = dao.observeAll()

    fun observeForBook(bookId: String): Flow<List<VocabEntryEntity>> = dao.observeForBook(bookId)

    suspend fun isSaved(word: String, bookId: String): Boolean = dao.existsInBook(word.trim(), bookId)

    suspend fun saveEnglish(entry: EnglishDictEntry, bookId: String, bookTitle: String, chapterIndex: Int): Long =
        dao.insert(
            VocabEntryEntity(
                word = entry.word,
                kind = VocabKind.ENGLISH,
                phonetic = entry.phonetic,
                pos = entry.pos,
                translation = entry.translation,
                bookId = bookId,
                bookTitle = bookTitle,
                chapterIndex = chapterIndex,
                tags = entry.tags.joinToString(" "),
                createdAt = System.currentTimeMillis(),
            ),
        )

    suspend fun saveChineseChar(entry: ChineseCharEntry, bookId: String, bookTitle: String, chapterIndex: Int): Long =
        dao.insert(
            VocabEntryEntity(
                word = entry.word,
                kind = VocabKind.CHINESE_CHAR,
                phonetic = entry.pinyin,
                pos = entry.radicals,
                translation = entry.explanation,
                bookId = bookId,
                bookTitle = bookTitle,
                chapterIndex = chapterIndex,
                tags = "",
                createdAt = System.currentTimeMillis(),
            ),
        )

    suspend fun saveIdiom(entry: ChineseIdiomEntry, bookId: String, bookTitle: String, chapterIndex: Int): Long =
        dao.insert(
            VocabEntryEntity(
                word = entry.word,
                kind = VocabKind.CHINESE_IDIOM,
                phonetic = entry.pinyin,
                pos = "",
                translation = entry.explanation,
                bookId = bookId,
                bookTitle = bookTitle,
                chapterIndex = chapterIndex,
                tags = "",
                createdAt = System.currentTimeMillis(),
            ),
        )

    suspend fun delete(id: Long) = dao.delete(id)

    suspend fun setMastery(id: Long, level: Int) = dao.setMastery(id, level.coerceIn(0, 2))

    suspend fun count(): Int = dao.count()
}
