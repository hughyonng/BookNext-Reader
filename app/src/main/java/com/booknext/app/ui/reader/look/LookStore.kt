package com.booknext.app.ui.reader.look

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** 一本书单独记住的设置 */
data class BookLook(
    /** null = 还没选过，用自动判断 */
    val vertical: Boolean? = null,
    /** 繁简：none / s / t / tw / hk */
    val zh: String = "none",
    val zhPhrases: Boolean = true,
    /** 已经提示过「这本书是繁体，要转成简体吗」 */
    val zhAsked: Boolean = false,
    /** PDF：original / reflow；null = 按判定结果（文字版默认电子书） */
    val pdfForm: String? = null,
    /** PDF 判定结果缓存（PdfKind 名字） */
    val pdfKind: String? = null,
    /** PDF 原版视图 */
    val pdfPaged: Boolean = false,
    /** width 适宽 / height 适高 */
    val pdfFit: String = "width",
    val pdfZoom: Float = 1f,
    /** PDF 夜间反色 */
    val pdfInvert: Boolean? = null,
    /** 电子书形态（重排 / 繁简转换后的 EPUB）里读到第几个文件 */
    val altPos: Int = -1,
)

/**
 * 阅读外观的存储（SharedPreferences + JSON），界面通过 [look] 实时拿到最新值。
 * 存在 App 私有目录，参与 Android 自动备份。
 */
@Singleton
class LookStore @Inject constructor(@ApplicationContext ctx: Context) {

    private val sp = ctx.getSharedPreferences("reader_look", Context.MODE_PRIVATE)

    private val _look = MutableStateFlow(read())
    val look: StateFlow<Look> = _look

    fun update(f: (Look) -> Unit = {}, block: (Look) -> Look) {
        val n = block(_look.value)
        _look.value = n
        sp.edit().putString("look", toJson(n).toString()).apply()
        f(n)
    }

    fun set(l: Look) = update { l }

    fun book(bookId: String): BookLook = try {
        sp.getString("b_$bookId", null)?.let { bookFrom(JSONObject(it)) } ?: BookLook()
    } catch (_: Exception) { BookLook() }

    fun updateBook(bookId: String, block: (BookLook) -> BookLook): BookLook {
        val n = block(book(bookId))
        sp.edit().putString("b_$bookId", bookTo(n).toString()).apply()
        _bookTick.value = _bookTick.value + 1
        return n
    }

    private val _bookTick = MutableStateFlow(0)
    /** 按书设置有变化时加 1（界面据此刷新） */
    val bookTick: StateFlow<Int> = _bookTick

    /** 备份用：全部原始键值 */
    fun exportAll(): JSONObject = JSONObject().also { o -> sp.all.forEach { (k, v) -> if (v is String) o.put(k, v) } }

    fun importAll(o: JSONObject, overwrite: Boolean) {
        val e = sp.edit()
        if (overwrite) e.clear()
        o.keys().forEach { k -> e.putString(k, o.optString(k)) }
        e.commit()
        _look.value = read()
        _bookTick.value = _bookTick.value + 1
    }

    private fun read(): Look = try {
        sp.getString("look", null)?.let { fromJson(JSONObject(it)) } ?: Look()
    } catch (_: Exception) { Look() }

    // ── JSON ──

    private fun toJson(l: Look, nested: Boolean = true): JSONObject = JSONObject().apply {
        put("theme", l.theme)
        l.customBg?.let { put("customBg", it) }
        l.customFg?.let { put("customFg", it) }
        put("font", l.font); put("fontSize", l.fontSize); put("lineSpacing", l.lineSpacing.toDouble())
        put("paraSpacing", l.paraSpacing.toDouble()); put("indent", l.indent); put("margin", l.margin)
        put("justify", l.justify); put("letterSpacing", l.letterSpacing.toDouble()); put("boldText", l.boldText)
        put("dim", l.dim.toDouble()); put("paged", l.paged); put("pageAnim", l.pageAnim); put("volumeKeys", l.volumeKeys)
        put("edgeInfo", l.edgeInfo); put("tapMode", l.tapMode); put("immersive", l.immersive)
        put("nightAuto", l.nightAuto); put("nightFrom", l.nightFrom); put("nightTo", l.nightTo); put("nightByTimer", l.nightByTimer)
        put("eyeMinutes", l.eyeMinutes); put("bigLevel", l.bigLevel); put("autoPage", l.autoPage); put("autoSeconds", l.autoSeconds)
        put("oneHand", l.oneHand); put("appearance", l.appearance); put("dynamicColor", l.dynamicColor)
        if (nested) {
            put("scenes", JSONArray(l.scenes))
            put("saved", JSONObject().also { s -> l.saved.forEach { (k, v) -> s.put(k, toJson(v, false)) } })
        }
    }

    private fun fromJson(o: JSONObject): Look {
        val d = Look()
        val scenes = o.optJSONArray("scenes")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        val saved = HashMap<String, Look>()
        o.optJSONObject("saved")?.let { s -> s.keys().forEach { k -> saved[k] = fromJson(s.getJSONObject(k)) } }
        return Look(
            theme = o.optString("theme", d.theme),
            customBg = if (o.has("customBg")) o.getInt("customBg") else null,
            customFg = if (o.has("customFg")) o.getInt("customFg") else null,
            font = o.optString("font", d.font),
            fontSize = o.optInt("fontSize", d.fontSize),
            lineSpacing = o.optDouble("lineSpacing", d.lineSpacing.toDouble()).toFloat(),
            paraSpacing = o.optDouble("paraSpacing", d.paraSpacing.toDouble()).toFloat(),
            indent = o.optBoolean("indent", d.indent),
            margin = o.optInt("margin", d.margin),
            justify = o.optBoolean("justify", d.justify),
            letterSpacing = o.optDouble("letterSpacing", 0.0).toFloat(),
            boldText = o.optBoolean("boldText", false),
            dim = o.optDouble("dim", 0.0).toFloat(),
            paged = o.optBoolean("paged", d.paged),
            pageAnim = o.optString("pageAnim", d.pageAnim),
            volumeKeys = o.optBoolean("volumeKeys", false),
            edgeInfo = o.optBoolean("edgeInfo", true),
            tapMode = o.optString("tapMode", d.tapMode),
            immersive = o.optBoolean("immersive", false),
            scenes = scenes,
            saved = saved,
            nightAuto = o.optBoolean("nightAuto", false),
            nightFrom = o.optInt("nightFrom", d.nightFrom),
            nightTo = o.optInt("nightTo", d.nightTo),
            nightByTimer = o.optBoolean("nightByTimer", false),
            eyeMinutes = o.optInt("eyeMinutes", d.eyeMinutes),
            bigLevel = o.optInt("bigLevel", d.bigLevel),
            autoPage = o.optBoolean("autoPage", false),
            autoSeconds = o.optInt("autoSeconds", d.autoSeconds),
            oneHand = o.optBoolean("oneHand", false),
            appearance = o.optString("appearance", d.appearance),
            dynamicColor = o.optBoolean("dynamicColor", false),
        )
    }

    private fun bookTo(b: BookLook) = JSONObject().apply {
        b.vertical?.let { put("vertical", it) }
        put("zh", b.zh); put("zhPhrases", b.zhPhrases); put("zhAsked", b.zhAsked)
        b.pdfForm?.let { put("pdfForm", it) }
        b.pdfKind?.let { put("pdfKind", it) }
        put("pdfPaged", b.pdfPaged); put("pdfFit", b.pdfFit); put("pdfZoom", b.pdfZoom.toDouble())
        b.pdfInvert?.let { put("pdfInvert", it) }
        put("altPos", b.altPos)
    }

    private fun bookFrom(o: JSONObject) = BookLook(
        vertical = if (o.has("vertical")) o.getBoolean("vertical") else null,
        zh = o.optString("zh", "none"),
        zhPhrases = o.optBoolean("zhPhrases", true),
        zhAsked = o.optBoolean("zhAsked", false),
        pdfForm = if (o.has("pdfForm")) o.getString("pdfForm") else null,
        pdfKind = if (o.has("pdfKind")) o.getString("pdfKind") else null,
        pdfPaged = o.optBoolean("pdfPaged", false),
        pdfFit = o.optString("pdfFit", "width"),
        pdfZoom = o.optDouble("pdfZoom", 1.0).toFloat(),
        pdfInvert = if (o.has("pdfInvert")) o.getBoolean("pdfInvert") else null,
        altPos = o.optInt("altPos", -1),
    )
}
