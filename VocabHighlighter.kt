package com.booknext.app.dictionary

/**
 * 分级显色：根据每个英文单词命中的考试等级，算出要变色的文字区间。
 * 纯函数，不依赖 Android/Compose——颜色用 ARGB Long 表示，调用方自己转成 Compose 的 Color(long)。
 */
object VocabHighlighter {
    data class HighlightRange(val start: Int, val end: Int, val word: String, val tier: VocabTier)

    private val WORD_REGEX = Regex("[A-Za-z][A-Za-z'-]*")

    /**
     * 找出 [text] 里每个英文单词的位置，只保留命中 [tierByWord]（单词小写 -> 它的分级集合，
     * 来自 [com.booknext.app.dictionary.DictionaryLookup.tiersFor] 的批量查询结果）且至少一个分级
     * 落在 [enabledTiers] 里的单词。每个单词只取"最醒目"的那一个分级上色——按 [VocabTier] 声明顺序，
     * 序号越大（越偏向专八/雅思/托福/GRE）优先级越高，这样一个词同时是四级和专八时显示专八的颜色。
     */
    fun highlight(text: String, tierByWord: Map<String, Set<VocabTier>>, enabledTiers: Set<VocabTier>): List<HighlightRange> {
        if (enabledTiers.isEmpty() || tierByWord.isEmpty() || text.isEmpty()) return emptyList()
        val out = ArrayList<HighlightRange>()
        for (m in WORD_REGEX.findAll(text)) {
            val raw = m.value
            val word = raw.lowercase()
            val tiers = tierByWord[word] ?: continue
            val shown = tiers.filter { it in enabledTiers }
            if (shown.isEmpty()) continue
            val tier = shown.maxByOrNull { it.ordinal } ?: continue
            out.add(HighlightRange(m.range.first, m.range.last + 1, raw, tier))
        }
        return out
    }

    /** 每个分级的显示颜色（ARGB，含 alpha），纸感配色，不用纯饱和色。这是默认值——用户在"译文管理"里可以逐个换，
     * 真正生效的颜色来自 ReaderPrefs.vocabColor(tier)，没换过时才落到这里的默认值。 */
    val TIER_COLOR: Map<VocabTier, Long> = mapOf(
        // 中考(ZK)已下线，这个颜色槽位转给新加的考研(KY)用，不浪费、也不用再挑一个新颜色。
        VocabTier.KY to 0xFF8D6E63L,
        VocabTier.GK to 0xFF6D4C41L,
        VocabTier.CET4 to 0xFF1E88E5L,
        VocabTier.CET6 to 0xFF1565C0L,
        VocabTier.IELTS to 0xFF43A047L,
        VocabTier.TOEFL to 0xFF2E7D32L,
        VocabTier.TEM8 to 0xFFE65100L,
        VocabTier.GRE to 0xFFAD1457L,
    )

    /** "用户主动全部取消勾选"的哨兵值——和"这个设置项从来没存过"（真正的空字符串）区分开，不然两种情况
     * 都长得像空，之前出过"取消最后一个勾选，结果变回全选"的 bug（空字符串被当成没配置过）。 */
    private const val NONE_MARKER = "__none__"

    /** 设置里"只看这几个等级"的勾选状态和 ReaderPrefs 存的空格分隔字符串互转。 */
    fun parseEnabledTiers(stored: String): Set<VocabTier> {
        if (stored.isBlank()) return VocabTier.entries.toSet() // 没存过时默认全部等级都显示
        if (stored.trim() == NONE_MARKER) return emptySet() // 用户主动全部取消勾选，允许"一个都不选"
        val keys = stored.trim().split(Regex("\\s+")).toSet()
        return VocabTier.entries.filter { it.tag in keys }.toSet()
    }

    fun serializeEnabledTiers(tiers: Set<VocabTier>): String =
        if (tiers.isEmpty()) NONE_MARKER else tiers.joinToString(" ") { it.tag }
}
