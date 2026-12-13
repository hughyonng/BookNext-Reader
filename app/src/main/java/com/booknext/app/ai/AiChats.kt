package com.booknext.app.ai

import android.content.Context
import com.booknext.app.ai.access.EgressTier
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** 回答引用的一段原文：编号、在第几章的哪里、章节名、一小段原文（点一下跳回去） */
data class CiteRef(val n: Int, val chapter: Int, val progression: Double, val title: String, val snippet: String)

/** 知识库归纳的可追溯来源。它不等同于原文引用，界面必须分层展示。 */
data class KnowledgeCite(
    val id: String,
    val kind: String,
    val startChapter: Int,
    val endChapter: Int,
    val quote: String = "",
    val evidenceId: String? = null,
)

/** 问这本书的一问一答；[engine] 是回答用的 AI 引擎（第八批，老记录里没有 = 空） */
data class ChatTurn(
    val question: String,
    val answer: String,
    val cites: List<CiteRef> = emptyList(),
    val engine: String = "",
    val knowledgeCites: List<KnowledgeCite> = emptyList(),
    val toolTimeline: List<ChatToolEvent> = emptyList(),
)

/** 通用聊天全局共享；书籍问答按书保存。 */
enum class ChatKind(val key: String) {
    GENERAL("general"),
    BOOK("book");

    companion object {
        fun of(value: String?): ChatKind = entries.firstOrNull { it.key == value } ?: BOOK
    }
}

/** 保存下来的一次对话 */
data class SavedChat(
    val id: String,
    val title: String,
    val turns: List<ChatTurn>,
    val updatedAt: Long = System.currentTimeMillis(),
    /** 老书籍对话没有这个字段，读取时默认 BOOK。 */
    val kind: ChatKind = ChatKind.BOOK,
    /** 会话级敏感上下文最多到过的出境级别；旧记录默认 T0。 */
    val maxEgressTier: EgressTier = EgressTier.T0,
    /** 置顶对话始终排在普通对话之前；旧记录默认 false。 */
    val pinned: Boolean = false,
)

/** 「问这本书」对话的存取格式（纯函数，可单元测试） */
object AiChats {
    const val KEEP = 30
    /** 通用聊天共用一个全局文件；书籍问答仍按 bookKey 分开。 */
    const val GENERAL_STORE_KEY = "__general_chat__"

    fun newId(): String = UUID.randomUUID().toString().take(12)

    /** 对话标题：第一个问题的前 18 个字 */
    fun titleFor(question: String): String {
        val q = question.trim().replace(Regex("\\s+"), " ")
        return if (q.length <= 18) q.ifEmpty { "未命名对话" } else q.take(18) + "…"
    }

    fun encode(list: List<SavedChat>): String = MiniJson.write(list.map { c ->
        mapOf(
            "id" to c.id, "title" to c.title, "updatedAt" to c.updatedAt,
            "kind" to c.kind.key,
            "maxEgressTier" to c.maxEgressTier.name,
            "pinned" to c.pinned,
            "turns" to c.turns.map { t ->
                mapOf(
                    "q" to t.question, "a" to t.answer, "e" to t.engine,
                    "cites" to t.cites.map { r -> mapOf("n" to r.n, "ch" to r.chapter, "p" to r.progression, "t" to r.title, "s" to r.snippet) },
                    "tools" to ChatToolTimeline.encode(t.toolTimeline),
                    "knowledgeCites" to t.knowledgeCites.map { k ->
                        mapOf(
                            "id" to k.id, "kind" to k.kind, "start" to k.startChapter,
                            "end" to k.endChapter, "quote" to k.quote, "evidenceId" to k.evidenceId,
                        )
                    },
                )
            },
        )
    })

    /** 读取；格式坏了的条目跳过，整个坏了返回空列表 */
    fun decode(raw: String?): List<SavedChat> {
        val arr = MiniJson.arr(MiniJson.parseOrNull(raw ?: return emptyList())) ?: return emptyList()
        return arr.mapNotNull { v ->
            val m = MiniJson.obj(v) ?: return@mapNotNull null
            val id = MiniJson.str(m["id"]) ?: return@mapNotNull null
            val turns = (MiniJson.arr(m["turns"]) ?: emptyList()).mapNotNull { tv ->
                val t = MiniJson.obj(tv) ?: return@mapNotNull null
                val q = MiniJson.str(t["q"]) ?: return@mapNotNull null
                val cites = (MiniJson.arr(t["cites"]) ?: emptyList()).mapNotNull { rv ->
                    val r = MiniJson.obj(rv) ?: return@mapNotNull null
                    CiteRef(
                        (r["n"] as? Number)?.toInt() ?: return@mapNotNull null,
                        (r["ch"] as? Number)?.toInt() ?: 0,
                        (r["p"] as? Number)?.toDouble() ?: 0.0,
                        MiniJson.str(r["t"]).orEmpty(),
                        MiniJson.str(r["s"]).orEmpty(),
                    )
                }
                val knowledgeCites = (MiniJson.arr(t["knowledgeCites"]) ?: emptyList()).mapNotNull { kv ->
                    val k = MiniJson.obj(kv) ?: return@mapNotNull null
                    val id = MiniJson.str(k["id"]) ?: return@mapNotNull null
                    val start = (k["start"] as? Number)?.toInt() ?: 0
                    val end = (k["end"] as? Number)?.toInt() ?: start
                    KnowledgeCite(
                        id = id,
                        kind = MiniJson.str(k["kind"]).orEmpty(),
                        startChapter = start,
                        endChapter = end,
                        quote = MiniJson.str(k["quote"]).orEmpty(),
                        evidenceId = MiniJson.str(k["evidenceId"]),
                    )
                }
                ChatTurn(
                    question = q,
                    answer = MiniJson.str(t["a"]).orEmpty(),
                    cites = cites,
                    engine = MiniJson.str(t["e"]).orEmpty(),
                    knowledgeCites = knowledgeCites,
                    toolTimeline = ChatToolTimeline.decode(MiniJson.arr(t["tools"]) ?: emptyList()),
                )
            }
            if (turns.isEmpty()) null
            else SavedChat(id, MiniJson.str(m["title"]).orEmpty().ifEmpty { titleFor(turns.first().question) }, turns,
                (m["updatedAt"] as? Number)?.toLong() ?: 0L, ChatKind.of(MiniJson.str(m["kind"])),
                EgressTier.entries.firstOrNull { it.name == MiniJson.str(m["maxEgressTier"]) } ?: EgressTier.T0,
                m["pinned"] as? Boolean ?: false)
        }
    }

    /** 放进列表（同 id 覆盖），置顶优先，再按更新时间从新到旧，只留最近 [keep] 条 */
    fun upsert(list: List<SavedChat>, chat: SavedChat, keep: Int = KEEP): List<SavedChat> =
        (list.filterNot { it.id == chat.id } + chat)
            .sortedWith(compareByDescending<SavedChat> { it.pinned }.thenByDescending { it.updatedAt })
            .take(keep)

    fun remove(list: List<SavedChat>, id: String): List<SavedChat> = list.filterNot { it.id == id }

    fun rename(list: List<SavedChat>, id: String, title: String): List<SavedChat> {
        val clean = title.trim().take(40)
        if (clean.isBlank()) return list
        return list.map { if (it.id == id) it.copy(title = clean) else it }
            .sortedWith(compareByDescending<SavedChat> { it.pinned }.thenByDescending { it.updatedAt })
    }

    fun setPinned(list: List<SavedChat>, id: String, pinned: Boolean): List<SavedChat> =
        list.map { if (it.id == id) it.copy(pinned = pinned) else it }
            .sortedWith(compareByDescending<SavedChat> { it.pinned }.thenByDescending { it.updatedAt })
}

/** 每本书一个文件：files/ai_chats/<书的键的 SHA-1>.json（只在本机） */
@Singleton
class AiChatStore @Inject constructor(@ApplicationContext private val ctx: Context) {
    private fun file(bookKey: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(bookKey.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return File(File(ctx.filesDir, "ai_chats").apply { mkdirs() }, "$h.json")
    }

    suspend fun load(bookKey: String): List<SavedChat> = withContext(Dispatchers.IO) {
        runCatching { file(bookKey).takeIf { it.exists() }?.readText() }.getOrNull().let { AiChats.decode(it) }
    }

    suspend fun save(bookKey: String, list: List<SavedChat>) = withContext(Dispatchers.IO) {
        runCatching {
            val f = file(bookKey)
            if (list.isEmpty()) f.delete() else {
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(AiChats.encode(list))
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            }
        }
        Unit
    }
}
