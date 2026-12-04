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
 *
 * 本轮新增：原来「每个候选实体做一次 answer.contains(name) 子串查找」是 O(实体数 × 回答长度)——超长篇
 * 全书的已知实体表（人物+地点）可能有几千条，每次问答结束后都要把回答文本整个扫几千遍。换成
 * Aho-Corasick 多模式匹配（见 [AhoCorasick]）：先用候选名字建一次自动机（Trie + fail 指针），
 * 再对回答文本只扫一遍，就能拿到所有命中的名字，复杂度降到 O(实体字符总数 + 回答长度)。过滤规则
 * （长度>=2、首次出场晚于已读、去重）和排序规则都和之前完全一样，只是「判断是否出现」这一步换了
 * 实现，结果和之前的逐个 contains 查找完全一致。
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
        val candidates = entities.asSequence()
            .filter { it.name.trim().length >= 2 && it.firstChapter > readChapter }
            .distinctBy { it.name }
            .toList()
        if (candidates.isEmpty()) return emptyList()
        val hitIndices = AhoCorasick(candidates.map { it.name }).matchedPatternIndices(answer)
        return candidates.withIndex()
            .filter { (index, _) -> index in hitIndices }
            .map { (_, entity) -> entity }
            .sortedBy { it.firstChapter }
            .map { it.name }
    }

    /**
     * Aho-Corasick 多模式匹配：对一批模式串建一次自动机（Trie + BFS 建 fail 指针），之后对任意文本
     * 只需扫一遍就能找出所有命中的模式（这里只要「有没有出现」，不需要位置，所以 [matchedPatternIndices]
     * 返回命中模式在原列表里的下标集合）。标准构造，这里只在 [SpoilerGuard] 内部用，不对外暴露。
     *
     * 为了避免到处写可空类型，[Node.fail] 不用 `Node?`，根节点的 fail 直接指向自己（标准做法），
     * 其余节点在 BFS 阶段被赋上真正的 fail 指针，构造完成后不会再有节点指向临时占位值。
     */
    private class AhoCorasick(patterns: List<String>) {
        private class Node {
            val children = HashMap<Char, Node>()
            var fail: Node = this
            /** 这个节点正好是某个完整模式串的结尾时，记它在 patterns 列表里的下标；不是结尾则是 -1 */
            var patternIndex: Int = -1
        }

        private val root = Node()

        init {
            // 建 Trie：每个模式串从根出发，沿字符逐层建节点，终点记下标
            patterns.forEachIndexed { index, pattern ->
                var node = root
                for (ch in pattern) node = node.children.getOrPut(ch) { Node() }
                node.patternIndex = index
            }
            // BFS 建 fail 指针：根的直接子节点 fail 指向根；更深的节点 fail 指向"把当前路径去掉首字符后，
            // 在自动机里还能走到的最长后缀对应的节点"，这是 Aho-Corasick 的标准构造
            val queue = ArrayDeque<Node>()
            for (child in root.children.values) {
                child.fail = root
                queue.add(child)
            }
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                for ((ch, child) in cur.children) {
                    var f = cur.fail
                    while (f !== root && f.children[ch] == null) f = f.fail
                    child.fail = f.children[ch] ?: root
                    queue.add(child)
                }
            }
        }

        /** 扫一遍 [text]，返回命中的所有模式在构造时传入列表里的下标（去重，不含位置、不含次数）。 */
        fun matchedPatternIndices(text: String): Set<Int> {
            val hits = mutableSetOf<Int>()
            var node = root
            for (ch in text) {
                while (node !== root && node.children[ch] == null) node = node.fail
                node = node.children[ch] ?: root
                // 沿 fail 链往上收集：当前节点和它的每一层 fail 祖先，只要是某个模式的结尾就算命中
                // （标准 Aho-Corasick 的输出函数，保证嵌套/互相前缀的模式都不会漏）
                var n = node
                while (n !== root) {
                    if (n.patternIndex >= 0) hits.add(n.patternIndex)
                    n = n.fail
                }
            }
            return hits
        }
    }
}
