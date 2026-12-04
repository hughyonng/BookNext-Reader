package com.booknext.app.ai

/**
 * B9：人物卡——程序直接从 B4/B8 知识库的人物表（[CharacterMerger.MergedCharacter]）组装成一份可展示的
 * 卡片数据，不经过 AI（计划书 17.2 原文：「人物页签的内容是程序从知识库拿的，不用 AI」）。
 *
 * 这里只负责两件事，都是纯函数、可单元测试：
 * - [findHit]：长按选中的文字精确命中人物表里的某个名字（主名字或它的别名）时，找到对应的人物——
 *   命中的是别名条目（[CharacterMerger.MergedCharacter.possibleAliasOf] 非空）时，规范化到它指向的
 *   出场次数更多的主条目，避免长按一个别名却看到一张信息很少的小卡片。
 * - [build]：给一个已知的主条目，把指向它的别名条目名字收集成列表，一起打包成 [View]。
 *
 * 已知限制（继承自 [CharacterMerger] 的限制）：只做精确名字匹配，模型给的名字写法本身不稳定时
 * （比如"唐戴斯"和"埃德蒙·唐戴斯"）判不出是别名，这不是这里能修的，需要更好的抽取提示词。
 * 「重名但其实是两个人」的情况当前数据模型也分不出来——按名字分组本身就假设了同名=同一人。
 */
object CharacterCard {
    /** 人物卡要展示的一份数据：主条目 + 指向它的别名列表（按出场次数从多到少，和 [character] 自身保持一致的粒度） */
    data class View(
        val character: CharacterMerger.MergedCharacter,
        val aliases: List<String>,
    )

    /**
     * [text] 精确命中 [characters] 里某个人物的名字（主名字或别名）时，返回规范化后的卡片数据；
     * 没命中（文字是空白、或者不是任何已知人物/别名的精确名字）返回 null——不现编，交给调用方显示「未收录」。
     */
    fun findHit(text: String, characters: List<CharacterMerger.MergedCharacter>): View? {
        val name = text.trim()
        if (name.isEmpty() || characters.isEmpty()) return null
        val hit = characters.firstOrNull { it.name == name } ?: return null
        val canonical = resolveCanonical(hit, characters)
        return build(canonical, characters)
    }

    /** 命中的是别名条目时，规范化到它 [CharacterMerger.MergedCharacter.possibleAliasOf] 指向的主条目；
     * 命中的本来就是主条目（possibleAliasOf 为空），或者它指向的名字在列表里找不到，原样返回。 */
    private fun resolveCanonical(hit: CharacterMerger.MergedCharacter, all: List<CharacterMerger.MergedCharacter>): CharacterMerger.MergedCharacter {
        val target = hit.possibleAliasOf ?: return hit
        return all.firstOrNull { it.name == target } ?: hit
    }

    /** 把 [character] 和「哪些条目的 possibleAliasOf 指向它」收集到的别名列表一起打包 */
    fun build(character: CharacterMerger.MergedCharacter, all: List<CharacterMerger.MergedCharacter>): View =
        View(character, all.filter { it.possibleAliasOf == character.name }.map { it.name })
}
