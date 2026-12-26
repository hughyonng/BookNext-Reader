package com.booknext.app.offline

/**
 * 离线词典数据（英汉词典 + 汉语单字/成语词典），和离线翻译模型用同一套下载/续传/校验机制
 * （[ModelStore]），但这不是 AI 模型，是纯数据文件（SQLite），体积小得多。
 *
 * 数据来源与构建方式见仓库 tools/build_dictionary.py 和 .github/workflows/build-dictionary.yml：
 * ECDICT（词频/四级/六级/雅思/托福/GRE 标记）+ 专四专八词表（补充专八标记）+ 新华字典
 * （汉字 + 成语）。构建产物发布在 GitHub Release（tag: dict-v1）。
 *
 * [sizeBytes]/[sha256] 来自 2026-12-26 发布的 dict-v1 版本，换新版本只改这个文件。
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
        ModelPage("GitHub Release dict-v1", "https://github.com/hughyonng/BookNext-Reader/releases/tag/dict-v1"),
    )

    /** 离线词典全套：英汉词典（四级/六级/专八/雅思/托福/GRE 标记）+ 汉语单字 + 成语 */
    val FULL = DictionaryAsset(
        id = "dict-v1",
        label = "离线词典全套",
        note = "英汉词典（含四级/六级/专八/雅思/托福/GRE 分级标记）+ 汉语单字字典 + 成语词典",
        fileName = "booknext_dict_v1.db",
        sizeBytes = 21_073_920L,
        sha256 = "faf2716c753b4042efdd8e42058c5b09d2f8c26eb40dd0787dad74a67af3b4c4",
        sources = listOf(
            ModelSource(
                "GitHub Release",
                "https://github.com/hughyonng/BookNext-Reader/releases/download/dict-v1/booknext_dict_v1.db",
            ),
        ),
        pages = PAGES,
        recommended = true,
    )

    val ALL: List<DictionaryAsset> = listOf(FULL)

    fun byId(id: String?): DictionaryAsset? = ALL.firstOrNull { it.id == id }
}
