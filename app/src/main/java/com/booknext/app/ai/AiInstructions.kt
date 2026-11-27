package com.booknext.app.ai

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** 解读面板里的一条指令（一键换个角度问），可以是内置的，也可以是用户自己建的 */
data class AiInstruction(
    val id: String,
    val name: String,
    val prompt: String,
    val builtin: Boolean = false,
)

/** 自定义指令的纯函数：默认列表、存取格式（JSON）、增删改、排序、校验 */
object AiInstructions {
    const val MAX_NAME = 12
    const val MAX_PROMPT = 400
    const val MAX_COUNT = 20

    val BUILTIN: List<AiInstruction> = listOf(
        AiInstruction("b.simple", "说得更简单", "请用更通俗、更简单的话再解释一遍，像讲给中学生听。", true),
        AiInstruction("b.background", "讲讲背景", "请多讲讲这段文字相关的时代背景、典故或作者背景（不要透露后文）。", true),
        AiInstruction("b.style", "分析写法", "请分析这段文字的写法：修辞、用词、结构和表达效果。", true),
        AiInstruction("b.example", "举个例子", "请举一个生活中的例子帮助理解这段话的意思。", true),
        AiInstruction("b.counter", "有没有不同看法", "请说说对这段观点可能的不同看法或反驳，以及各自的道理。", true),
        AiInstruction("b.life", "联系现实", "请结合现实生活，说说这段文字可以怎样理解和运用。", true),
    )

    fun encode(list: List<AiInstruction>): String = MiniJson.write(list.map {
        mapOf("id" to it.id, "name" to it.name, "prompt" to it.prompt, "builtin" to it.builtin)
    })

    /** 读取保存的列表；没存过、格式坏了都退回默认列表 */
    fun decode(raw: String?): List<AiInstruction> {
        if (raw.isNullOrBlank()) return BUILTIN
        val arr = MiniJson.arr(MiniJson.parseOrNull(raw)) ?: return BUILTIN
        val out = arr.mapNotNull { v ->
            val m = MiniJson.obj(v) ?: return@mapNotNull null
            val id = MiniJson.str(m["id"]) ?: return@mapNotNull null
            val name = MiniJson.str(m["name"])?.trim().orEmpty()
            val prompt = MiniJson.str(m["prompt"])?.trim().orEmpty()
            if (name.isEmpty() || prompt.isEmpty()) null
            else AiInstruction(id, name.take(MAX_NAME), prompt.take(MAX_PROMPT), m["builtin"] == true)
        }.distinctBy { it.id }
        return out
    }

    /** 名称和内容是否可用：返回错误说明，没问题返回 null */
    fun validate(name: String, prompt: String, others: List<AiInstruction>, editingId: String?): String? {
        val n = name.trim()
        val p = prompt.trim()
        return when {
            n.isEmpty() -> "请填写名称"
            n.length > MAX_NAME -> "名称最多 $MAX_NAME 个字"
            p.isEmpty() -> "请填写要 AI 做什么"
            p.length > MAX_PROMPT -> "内容最多 $MAX_PROMPT 个字"
            others.any { it.id != editingId && it.name == n } -> "已经有同名的指令了"
            editingId == null && others.size >= MAX_COUNT -> "最多 $MAX_COUNT 条，请先删掉一些"
            else -> null
        }
    }

    /** 新建（id 为空）或修改 */
    fun upsert(list: List<AiInstruction>, id: String?, name: String, prompt: String): List<AiInstruction> {
        val n = name.trim().take(MAX_NAME)
        val p = prompt.trim().take(MAX_PROMPT)
        if (id == null) return list + AiInstruction("u." + UUID.randomUUID().toString().take(8), n, p, false)
        return list.map { if (it.id == id) it.copy(name = n, prompt = p) else it }
    }

    fun remove(list: List<AiInstruction>, id: String): List<AiInstruction> = list.filterNot { it.id == id }

    /** 把第 [from] 条挪到第 [to] 个位置（越界时取边界） */
    fun move(list: List<AiInstruction>, from: Int, to: Int): List<AiInstruction> {
        if (from !in list.indices) return list
        val t = to.coerceIn(0, list.size - 1)
        if (from == t) return list
        val m = list.toMutableList()
        val item = m.removeAt(from)
        m.add(t, item)
        return m
    }

    /** 把删掉的内置指令补回来（放在最后），用户自建的不动 */
    fun restoreBuiltins(list: List<AiInstruction>): List<AiInstruction> =
        list + BUILTIN.filter { b -> list.none { it.id == b.id } }
}

/** 自定义指令保存在 SharedPreferences「ai_assistant」里（不进备份，和其他 AI 设置一样） */
@Singleton
class AiInstructionStore @Inject constructor(@ApplicationContext ctx: Context) {
    private val prefs = ctx.getSharedPreferences(AiSettings.PREFS, Context.MODE_PRIVATE)
    private val _list = MutableStateFlow(AiInstructions.decode(prefs.getString(KEY, null)))
    val list: StateFlow<List<AiInstruction>> = _list

    fun save(list: List<AiInstruction>) {
        prefs.edit().putString(KEY, AiInstructions.encode(list)).apply()
        _list.value = list
    }

    private companion object { const val KEY = "instructions" }
}
