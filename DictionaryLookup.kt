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
    /** 英文原版释义（ECDICT definition 字段），部分词条有，没有就是空字符串。 */
    val definition: String,
    /** 柯林斯星级 1~5，0 表示没有标注（多数生僻词没有）。 */
    val collins: Int,
    /** 是否是牛津 3000 核心词。 */
    val oxford: Boolean,
    /** 英式真实IPA音标（PronounceHow数据源，v5新增）。只有部分词有，没有时是空字符串——
     *  UI 这时退回用 [phonetic] 这一套文字、配两个locale的喇叭朗读（方向盘见离线词典设计说明第八节8.1）。 */
    val phoneticUk: String,
    /** 美式真实IPA音标（PronounceHow数据源，v5新增），同上规则。 */
    val phoneticUs: String,
    val tags: Set<String>,
)

/**
 * 英文查词结果，带上"是否经过词形还原"的信息——查 hoped 时，[entry] 是 hope 的释义，
 * [matchedForm] 是用户实际查的那个词（"hoped"），[isForm] 为 true；UI 按这个显示
 * "hoped 是 hope 的变形"。直接查到原形时 [isForm] 为 false。
 */
data class EnglishLookupResult(
    val entry: EnglishDictEntry,
    val matchedForm: String,
    val isForm: Boolean,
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
 * 汉语词语词典（dict_cn_ci，来自 pwxcoo/chinese-xinhua 的 ci.json）的一条结果。
 * 这张表只有词语文本和释义两个字段（没有拼音/部首），比成语表/单字表简单。
 */
data class ChineseWordEntry(
    val word: String,
    val explanation: String,
)

/** 第二份英文释义（CloudBytes-Academy，v5新增，dict_en_alt表）的一条记录——一个词可能对应
 *  好几条，分属韦氏1913版(webster1913)或WordNet(oewn)两个来源之一。 */
data class AltDictSense(
    val pos: String,
    val wordtype: String,
    val definition: String,
    val examples: List<String>,
    val source: String,
)

/** 一个词在第二份释义表里的全部结果，已经按来源分好组——韦氏和WordNet各一组，UI按这两组
 *  渲染成"韦氏"/"WordNet"两个可切换标签；没有对应来源时那一组是空列表。 */
data class AltDictionaryResult(
    val webster: List<AltDictSense>,
    val wordnet: List<AltDictSense>,
)

/**
 * 英文单词的分级标记（用于分级显色、生词本筛选）。tag 字符串来自 ECDICT 原生标记
 * （gk/cet4/cet6/ielts/toefl/gre/ky）加上本项目补充的 tem8（专八，ECDICT 本身没有）。
 * 去掉了中考(zk)——按用户要求下线；雅思(ielts)、考研(ky)继续用 ECDICT 自带标记，
 * 没找到更好的替代数据源（其余几项 v5 起已换成 mahavivo/english-wordlists 的权威词表）。
 */
enum class VocabTier(val tag: String, val label: String) {
    GK("gk", "高考"),
    CET4("cet4", "四级"),
    CET6("cet6", "六级"),
    TEM8("tem8", "专八"),
    KY("ky", "考研"),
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
        // v5 起 dict_en 多了 phonetic_uk/phonetic_us 两列；本机或用户手机上如果词典文件还没升级到
        // v5（还停在 v4），这两列不存在，直接查会抛 SQLiteException——这里先按 v5 的列查，查不了
        // 就退化成 v4 的列查，不让旧版本词典文件把查词功能整个搞挂，只是查不到双音标数据而已。
        runCatching { queryEnglishRow(d, clean, withPhoneticAccents = true) }
            .getOrElse { queryEnglishRow(d, clean, withPhoneticAccents = false) }
    }

    private fun queryEnglishRow(d: SQLiteDatabase, clean: String, withPhoneticAccents: Boolean): EnglishDictEntry? {
        val cols = if (withPhoneticAccents) {
            "word, phonetic, pos, translation, tag, definition, collins, oxford, phonetic_uk, phonetic_us"
        } else {
            "word, phonetic, pos, translation, tag, definition, collins, oxford"
        }
        d.rawQuery("SELECT $cols FROM dict_en WHERE word = ? COLLATE NOCASE LIMIT 1", arrayOf(clean)).use { c ->
            if (!c.moveToFirst()) return null
            return EnglishDictEntry(
                word = c.getString(0),
                phonetic = c.getString(1) ?: "",
                pos = c.getString(2) ?: "",
                translation = c.getString(3) ?: "",
                definition = c.getString(5) ?: "",
                collins = c.getInt(6),
                oxford = c.getInt(7) != 0,
                phoneticUk = if (withPhoneticAccents) c.getString(8) ?: "" else "",
                phoneticUs = if (withPhoneticAccents) c.getString(9) ?: "" else "",
                tags = (c.getString(4) ?: "").split(Regex("\\s+")).filter { it.isNotBlank() }.toSet(),
            )
        }
    }

    /**
     * 查一个英文单词，查不到就按词形变换反查表（dict_en_forms，见 tools/build_dictionary.py
     * 解析 ECDICT 的 exchange 字段生成）把它当成变形（hoped/hopes/hoping 这类）还原成原形
     * 再查一次。原形释义查到时返回的 [EnglishLookupResult.entry] 就是原形的释义，
     * [EnglishLookupResult.isForm] 标记这次是不是走了还原这一步，UI 用它决定要不要
     * 提示"xxx 是 yyy 的变形"。
     */
    suspend fun lookupEnglishWithForms(word: String): EnglishLookupResult? = withContext(Dispatchers.IO) {
        val clean = word.trim()
        if (clean.isEmpty()) return@withContext null
        val direct = lookupEnglish(clean)
        if (direct != null) {
            if (direct.phonetic.isNotBlank()) return@withContext EnglishLookupResult(direct, clean, isForm = false)
            // 词条本身存在（精确匹配成功），但这条词条自己没有音标——常见于 ECDICT 给某个变形词
            // 单独建了词条（比如"played"自己就有一条释义），却没给它自己的音标。这种情况下，
            // 如果这个词本身又能在词形变换表里查到对应的原形，就借原形的音标显示，好过干脆空着；
            // 释义仍然用它自己的（通常比原形更具体，比如会写"play的过去分词"）。
            val lemmaForBlank = lookupFormBlocking(clean)
            val lemmaEntry = lemmaForBlank?.let { lookupEnglish(it) }
            if (lemmaEntry != null && lemmaEntry.phonetic.isNotBlank()) {
                return@withContext EnglishLookupResult(direct.copy(phonetic = lemmaEntry.phonetic), clean, isForm = true)
            }
            return@withContext EnglishLookupResult(direct, clean, isForm = false)
        }
        val lemma = lookupFormBlocking(clean) ?: return@withContext null
        val entry = lookupEnglish(lemma) ?: return@withContext null
        EnglishLookupResult(entry, clean, isForm = true)
    }

    /** 查 dict_en_forms：变形（如 hoped）-> 原形（hope）。查不到返回 null。 */
    private fun lookupFormBlocking(form: String): String? {
        val d = db() ?: return null
        val clean = form.trim().lowercase()
        if (clean.isEmpty()) return null
        d.rawQuery("SELECT lemma FROM dict_en_forms WHERE form = ? LIMIT 1", arrayOf(clean)).use { c ->
            if (!c.moveToFirst()) return null
            return c.getString(0)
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

    /**
     * 查一个词语（2 字以上，比如"寄居""谋划"），不是单字也不是成语。见 dict_cn_ci，
     * 来自 pwxcoo/chinese-xinhua 的 ci.json（新增于 v2 词典，v1 只有单字表+成语表）。
     */
    suspend fun lookupWord(phrase: String): ChineseWordEntry? = withContext(Dispatchers.IO) {
        val d = db() ?: return@withContext null
        val clean = phrase.trim()
        if (clean.isEmpty()) return@withContext null
        d.rawQuery(
            "SELECT word, explanation FROM dict_cn_ci WHERE word = ? LIMIT 1",
            arrayOf(clean),
        ).use { c ->
            if (!c.moveToFirst()) return@withContext null
            ChineseWordEntry(
                word = c.getString(0),
                explanation = c.getString(1) ?: "",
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
     * 第一轮直接查 dict_en；没查到的词（大概率是 hoped/hopes 这类变形）再查一次
     * dict_en_forms 还原成原形，拿原形的分级标记回填给原来那个变形词——这样分级显色
     * 才能正确给变形词上色，不然"hoped"永远不会被认出来。
     */
    suspend fun tiersFor(words: Collection<String>): Map<String, Set<VocabTier>> = withContext(Dispatchers.IO) {
        tiersForBlocking(words)
    }

    /**
     * [tiersFor] 的同步版本——EPUB 渲染层的内容转换管线（[com.booknext.app.reader.withVocabHighlighted]）
     * 运行在 Readium 自己准备资源字节的线程上，不是协程上下文，拿不到 suspend 函数；逻辑和 [tiersFor] 完全一致，
     * 只是不切线程（调用方自己已经在后台线程）。两者共用这份实现，不重复维护一套 SQL。
     */
    fun tiersForBlocking(words: Collection<String>): Map<String, Set<VocabTier>> {
        val d = db() ?: return emptyMap()
        val distinct = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (distinct.isEmpty()) return emptyMap()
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
        val unresolved = distinct.filter { it !in result }
        if (unresolved.isNotEmpty()) {
            val formToWord = HashMap<String, String>() // 原形(小写) -> 第一个映射到它的变形词
            unresolved.chunked(400).forEach { batch ->
                val placeholders2 = batch.joinToString(",") { "?" }
                d.rawQuery("SELECT form, lemma FROM dict_en_forms WHERE form IN ($placeholders2)", batch.toTypedArray()).use { c ->
                    while (c.moveToNext()) {
                        val form = c.getString(0) ?: continue
                        val lemma = c.getString(1)?.lowercase() ?: continue
                        formToWord.putIfAbsent(lemma, form)
                    }
                }
            }
            if (formToWord.isNotEmpty()) {
                val lemmaTiers = tiersForBlockingDirect(d, formToWord.keys)
                lemmaTiers.forEach { (lemma, tiers) -> formToWord[lemma]?.let { form -> result[form] = tiers } }
            }
        }
        return result
    }

    /** [tiersForBlocking] 第一轮"精确匹配 dict_en"那部分抽出来的纯查询，给变形还原那一步复用。 */
    private fun tiersForBlockingDirect(d: SQLiteDatabase, words: Collection<String>): Map<String, Set<VocabTier>> {
        val result = HashMap<String, Set<VocabTier>>()
        words.chunked(400).forEach { batch ->
            val placeholders = batch.joinToString(",") { "?" }
            d.rawQuery("SELECT word, tag FROM dict_en WHERE word IN ($placeholders) COLLATE NOCASE", batch.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    val w = c.getString(0)?.lowercase() ?: continue
                    val tiers = VocabTier.fromTags(c.getString(1) ?: "")
                    if (tiers.isNotEmpty()) result[w] = tiers
                }
            }
        }
        return result
    }

    /** 查第二份释义（dict_en_alt，见 tools/build_dictionary.py）：按词精确匹配（大小写不敏感），
     *  一个词可能有好几条（不同词性/不同来源各一条），按 source 分组返回给 UI 渲染"韦氏"/"WordNet"
     *  两个可切换标签。词典没下载好、或这个词两边都查不到时返回两组都为空的结果，不抛异常。 */
    suspend fun lookupAlternateDefinitions(word: String): AltDictionaryResult = withContext(Dispatchers.IO) {
        val empty = AltDictionaryResult(emptyList(), emptyList())
        val d = db() ?: return@withContext empty
        val clean = word.trim()
        if (clean.isEmpty()) return@withContext empty
        // dict_en_alt 是 v5 才新建的表，本机或用户手机上如果词典文件还没升级到 v5（还停在更早的
        // 版本），这张表根本不存在，查会抛 SQLiteException——这里捕获异常退化成空结果（两组都为空），
        // UI 那边空结果就不显示"韦氏/WordNet"标签，和词典本身没收录这个词的表现完全一样，不会崩溃。
        runCatching {
            val webster = ArrayList<AltDictSense>()
            val wordnet = ArrayList<AltDictSense>()
            d.rawQuery(
                "SELECT pos, wordtype, definition, examples, source FROM dict_en_alt WHERE word = ? COLLATE NOCASE",
                arrayOf(clean),
            ).use { c ->
                while (c.moveToNext()) {
                    val examplesText = c.getString(3) ?: ""
                    val sense = AltDictSense(
                        pos = c.getString(0) ?: "",
                        wordtype = c.getString(1) ?: "",
                        definition = c.getString(2) ?: "",
                        examples = examplesText.split("\n").map { it.trim() }.filter { it.isNotEmpty() },
                        source = c.getString(4) ?: "",
                    )
                    when (sense.source) {
                        "webster1913" -> webster.add(sense)
                        "oewn" -> wordnet.add(sense)
                    }
                }
            }
            AltDictionaryResult(webster, wordnet)
        }.getOrDefault(empty)
    }

    fun close() {
        synchronized(this) {
            cached?.close()
            cached = null
        }
    }
}
