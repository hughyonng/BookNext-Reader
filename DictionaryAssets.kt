package com.booknext.app.offline

/**
 * 离线词典数据（英汉词典 + 汉语单字/成语词典），和离线翻译模型用同一套下载/续传/校验机制
 * （[ModelStore]），但这不是 AI 模型，是纯数据文件（SQLite），体积小得多。
 *
 * 数据来源与构建方式见仓库 tools/build_dictionary.py 和 .github/workflows/build-dictionary.yml：
 * ECDICT（词频/四级/六级/雅思/托福/GRE 标记）+ 专四专八词表（补充专八标记）+ 新华字典
 * （汉字 + 成语）。构建产物发布在 GitHub Release（tag: dict-v1）。
 *
 * v2（tag: dict-v2）新增了汉语词语词典（dict_cn_ci，来自 pwxcoo/chinese-xinhua 的 ci.json，
 * 264374 条），解决了 v1 只有单字表+成语表、多字词语查不到只能退化到首字的问题。
 * v3（tag: dict-v3）英汉词典（dict_en）不再按考试标记/频率排名过滤，取 ECDICT 全部有释义
 * 的词条（约 340 万条里挑出约 192 万条有中英文释义的），覆盖面不再局限于中高考/四级/六级/
 * 雅思/托福/GRE；同时新增英文词形变换反查表（dict_en_forms，来自 ECDICT 的 exchange 字段），
 * 查 hoped/hopes 这类变形词时能自动还原成 hope 再查一次（见 DictionaryLookup.kt）。
 * v4（tag: dict-v4）英汉词典（dict_en）补上了 ECDICT 原始数据里一直有、之前没接入的三个字段：
 * collins（柯林斯星级 1~5，常见词才有）、oxford（是否牛津3000核心词）、definition（英文原版
 * 释义，部分词条有）。这三个字段不是新数据源，只是把 ECDICT 已有的列补全，所以词条数量和 v3
 * 一致，只是体积变大（多了这三列的文本）。
 * [sizeBytes]/[sha256] 来自 2027-01-02 发布的 dict-v4 版本，换新版本只改这个文件。
 * v5（tag: dict-v5）新增：①PronounceHow/pronounce.how.data（CC BY-SA 4.0）的英式/美式真实IPA
 * 音标（phonetic_uk/phonetic_us两列，只有34805个词有，查词卡片配两个locale的喇叭朗读）；
 * ②CloudBytes-Academy/English-Dictionary-Open-Source（v2）的第二份释义（韦氏1913+WordNet，
 * 新增dict_en_alt表，一词多行，给查词卡片加"韦氏"/"WordNet"可切换标签）；③中考/高考/四级/
 * 六级/托福/GRE 六项考试标记原来用 ECDICT 自己的 tag 字段，核实后发现质量不可靠（四级词
 * 90%被顶替显示成六级颜色），v5起改用 mahavivo/english-wordlists 的权威词表（CET6只取官方
 * "新增词"部分，不跟CET4取并集，避免分级显色互相顶替）；雅思/考研继续用ECDICT自带标记；
 * ④中考这一级按要求下线，分级显色改成高考/四级/六级/专八/考研/雅思/托福/GRE八项。
 */
data class DictionaryAsset(
    override val id: String,
    override val label: String,
    override val note: String,
    override val fileName: String,
    override val sizeBytes: Long,
    override val sha256: String,
    override val sources: List<ModelSource>,
    override val pages: List<ModelPage> = emptyList(),
    override val recommended: Boolean = false,
    override val available: Boolean = true,
    override val unavailableReason: String = "",
) : ModelSpec {
    override val format: ModelFormat get() = ModelFormat.DICT
}

object DictionaryAssets {
    /** 下载页（说明页，用户自己下载时用） */
    private val PAGES = listOf(
        ModelPage("GitHub Release dict-v5", "https://github.com/hughyonng/BookNext-Reader/releases/tag/dict-v5"),
    )

    /** 离线词典全套：英汉词典（ECDICT 全量 + 词形变换反查 + 英美双音标）+ 汉语单字 + 词语 + 成语 + 第二份释义 */
    val FULL = DictionaryAsset(
        id = "dict-v5",
        label = "离线词典全套",
        note = "英汉词典（全量覆盖，含柯林斯星级/牛津3000核心词标记、英美双音标，支持词形变换查询）+ " +
            "汉语单字字典 + 词语词典 + 成语词典 + 第二份释义（韦氏1913+WordNet）",
        fileName = "booknext_dict_v5.db",
        sizeBytes = 222_195_712L,
        sha256 = "f001f8707e5d2dec4e35fed9ffcfaefda95c4dbc4904203721f961320959e1f9",
        sources = listOf(
            ModelSource(
                "GitHub Release",
                "https://github.com/hughyonng/BookNext-Reader/releases/download/dict-v5/booknext_dict_v5.db",
            ),
        ),
        pages = PAGES,
        recommended = true,
    )

    val ALL: List<DictionaryAsset> = listOf(FULL)

    fun byId(id: String?): DictionaryAsset? = ALL.firstOrNull { it.id == id }
}
