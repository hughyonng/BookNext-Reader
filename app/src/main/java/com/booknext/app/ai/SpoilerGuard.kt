package com.booknext.app.ai

/**
 * B8：防剧透加强。
 *
 * 现有「只用我读过的部分」开关（[com.booknext.app.ui.reader.AiBookViewModel] 的 `_guard`）保留不动——
 * 它管的是「喂给模型的材料」只给已读部分，这本身没问题。这里补的是开关管不到的那一层：模型（尤其是
 * 本机/云端小模型）很可能在预训练阶段就已经「认识」这本热门书，哪怕材料只给了已读部分，回答里仍可能
 * 冒出材料里没有、但书里确实后面才出现的人名/地名——这是 17.12.2 讲的根因之外的另一层风险，没法从
 * 材料组织方式上根治，只能事后扫描提醒。
 *
 * 纯函数，不碰协程/数据库，方便单元测试；调用方（[com.booknext.app.data.repository.ChapterKnowledgeRepository]）
 * 负责把人物+地点的「首次出场章节」查出来传进来。
 */
object SpoilerGuard {
    /** 一个已知实体（人物或地点）和它在全书里首次出场的章节号（从 0 开始） */
    data class KnownEntity(val name: String, val firstChapter: Int)

    /**
     * [answer] 里提到的、但首次出场章节晚于 [readChapter]（用户已读到的章节）的实体名，按首次出场
     * 章节从早到晚排序、去重。只做精确子串匹配；名字短于 2 个字的跳过（单字太容易误报，比如「他」
     * 恰好是某处地名的一部分）。[readChapter] 和 [entities] 都应该是已经按书本量级/防剧透口径算好的。
     */
    fun unreadMentions(answer: String, entities: List<KnownEntity>, readChapter: Int): List<String> {
        if (answer.isBlank() || entities.isEmpty()) return emptyList()
        return entities.asSequence()
            .filter { it.name.trim().length >= 2 && it.firstChapter > readChapter }
            .distinctBy { it.name }
            .filter { answer.contains(it.name) }
            .sortedBy { it.firstChapter }
            .map { it.name }
            .toList()
    }
}
