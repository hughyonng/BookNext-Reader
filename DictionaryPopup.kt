package com.booknext.app.ui.reader

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.data.repository.KnowledgeBookContentLoader
import com.booknext.app.data.repository.VocabRepository
import com.booknext.app.dictionary.ChineseCharEntry
import com.booknext.app.dictionary.AltDictSense
import com.booknext.app.dictionary.AltDictionaryResult
import com.booknext.app.dictionary.ChineseIdiomEntry
import com.booknext.app.dictionary.ChineseWordEntry
import com.booknext.app.dictionary.DictionaryLookup
import com.booknext.app.dictionary.EnglishLookupResult
import com.booknext.app.dictionary.VocabExample
import com.booknext.app.dictionary.VocabExampleSearch
import com.booknext.app.dictionary.VocabTier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 从长按选中的原始文字里取出要查的词：英文取第一个连续字母串，中文取前 1~8 个汉字（留够长度给词语/成语做最长匹配）。 */
object DictLookupKey {
    fun extract(raw: String): Pair<String, Boolean> {
        val trimmed = raw.trim()
        val enMatch = Regex("[A-Za-z][A-Za-z'-]*").find(trimmed)
        val hasChinese = trimmed.any { it.code in 0x4E00..0x9FFF }
        if (!hasChinese && enMatch != null) return enMatch.value to false
        if (hasChinese) {
            val chinese = trimmed.filter { it.code in 0x4E00..0x9FFF }
            return chinese.take(8) to true
        }
        return (enMatch?.value ?: trimmed) to false
    }
}

sealed class DictResult {
    data class English(val result: EnglishLookupResult) : DictResult()
    data class ChineseChar(val entry: ChineseCharEntry) : DictResult()
    data class ChineseIdiom(val entry: ChineseIdiomEntry) : DictResult()
    data class ChineseWord(val entry: ChineseWordEntry) : DictResult()
    object NotFound : DictResult()
    object DictionaryMissing : DictResult()
}

/** 查词卡片里"释义/韦氏/WordNet"三个可切换标签——释义永远存在（就是当前这份ECDICT/拼音释义），
 *  韦氏和WordNet只有查到第二份释义（见[AltDictionaryResult]）时才会出现对应标签。 */
enum class DictTab { PRIMARY, WEBSTER, WORDNET }

@HiltViewModel
class DictionaryPopupViewModel @Inject constructor(
    private val lookup: DictionaryLookup,
    private val vocabRepository: VocabRepository,
    private val contentLoader: KnowledgeBookContentLoader,
) : ViewModel() {
    var result by mutableStateOf<DictResult?>(null)
        private set
    var saved by mutableStateOf(false)
        private set

    /** 掌握度：0=未标记，1=生疏，2=熟悉。只有已经收藏到生词本的词才有意义——没收藏时点它会顺带收藏。 */
    var masteryLevel by mutableStateOf(0)
        private set

    /** 本书例句（见 [VocabExampleSearch]）：查到词条后顺手在这本书正文里找几句含这个词的句子。 */
    var examples by mutableStateOf<List<VocabExample>>(emptyList())
        private set
    var examplesLoading by mutableStateOf(false)
        private set
    var examplesError by mutableStateOf<String?>(null)
        private set

    /** 第二份释义（CloudBytes-Academy，韦氏1913+WordNet，v5新增），按来源分好的两组。 */
    var altDefinitions by mutableStateOf(AltDictionaryResult(emptyList(), emptyList()))
        private set
    /** 当前选中看哪一份释义——切词时重置回"释义"（ECDICT/拼音这份）。 */
    var selectedDictTab by mutableStateOf(DictTab.PRIMARY)
        private set

    private var savedEntryId: Long = 0L

    fun query(word: String, isChinese: Boolean, bookId: String) {
        result = null
        saved = false
        masteryLevel = 0
        savedEntryId = 0L
        examples = emptyList()
        examplesError = null
        examplesLoading = false
        altDefinitions = AltDictionaryResult(emptyList(), emptyList())
        selectedDictTab = DictTab.PRIMARY
        viewModelScope.launch {
            if (!lookup.isAvailable) {
                result = DictResult.DictionaryMissing
                return@launch
            }
            val r = if (isChinese) {
                lookupChineseLongestMatch(word) ?: DictResult.NotFound
            } else {
                lookup.lookupEnglishWithForms(word)?.let { DictResult.English(it) } ?: DictResult.NotFound
            }
            result = r
            // 查已收藏状态/掌握度/本书例句，都要用"实际命中的词条原形"去查——比如选中的是
            // "played"，但查字典、查生词本、查例句都按这个词本身（不是它的原形 play）来对齐，
            // 因为正文里出现的就是"played"这个字面。
            val resolvedWord = resolvedWordFor(r) ?: return@launch
            val existing = vocabRepository.findInBook(resolvedWord, bookId)
            saved = existing != null
            masteryLevel = existing?.masteryLevel ?: 0
            savedEntryId = existing?.id ?: 0L
            if (bookId.isNotBlank()) loadExamples(resolvedWord, bookId)
            // 第二份释义只对英文单词有意义（CloudBytes数据本身只有英文）——中文字/词/成语不查。
            if (r is DictResult.English) loadAltDefinitions(resolvedWord)
        }
    }

    fun selectDictTab(tab: DictTab) { selectedDictTab = tab }

    private fun loadAltDefinitions(word: String) {
        viewModelScope.launch {
            altDefinitions = lookup.lookupAlternateDefinitions(word)
        }
    }

    private fun resolvedWordFor(r: DictResult): String? = when (r) {
        is DictResult.English -> r.result.matchedForm
        is DictResult.ChineseChar -> r.entry.word
        is DictResult.ChineseIdiom -> r.entry.word
        is DictResult.ChineseWord -> r.entry.word
        else -> null
    }

    /** 生词本里"这本书的其他例句"：复用 [VocabExampleSearch] 纯文本切句+子串匹配，不接知识库/向量检索。 */
    private fun loadExamples(word: String, bookId: String) {
        examples = emptyList()
        examplesError = null
        examplesLoading = true
        viewModelScope.launch {
            try {
                // persist=false：只是弹窗里顺手查一下例句，不需要顺带把章节正文写回知识库表。
                val chapters = contentLoader.load(bookId, persist = false)
                val pairs = chapters.map { it.index to it.text }
                examples = VocabExampleSearch.findExamples(pairs, word, max = 3, excludeSentence = null)
            } catch (e: Exception) {
                examplesError = "这本书暂时读不到正文例句（${e.message ?: "未知原因"}）"
            } finally {
                examplesLoading = false
            }
        }
    }

    /**
     * 中文最长匹配：从选中文字的全长开始，依次缩短到 1 个字，每个长度先查词语表（dict_cn_ci）
     * 再查成语表，查到就直接返回；缩到 1 个字时改查单字表。这样"寄居贾府"这种词语表里有
     * 但不是成语的词，不会再退化成只查第一个字。
     */
    private suspend fun lookupChineseLongestMatch(text: String): DictResult? {
        for (len in text.length downTo 1) {
            val sub = text.take(len)
            if (len >= 2) {
                lookup.lookupWord(sub)?.let { return DictResult.ChineseWord(it) }
                lookup.lookupIdiom(sub)?.let { return DictResult.ChineseIdiom(it) }
            } else {
                lookup.lookupChineseChar(sub)?.let { return DictResult.ChineseChar(it) }
            }
        }
        return null
    }

    private suspend fun saveCurrentResult(bookId: String, bookTitle: String, chapterIndex: Int): Long? {
        val r = result ?: return null
        return when (r) {
            is DictResult.English -> vocabRepository.saveEnglish(r.result.entry, bookId, bookTitle, chapterIndex)
            is DictResult.ChineseChar -> vocabRepository.saveChineseChar(r.entry, bookId, bookTitle, chapterIndex)
            is DictResult.ChineseIdiom -> vocabRepository.saveIdiom(r.entry, bookId, bookTitle, chapterIndex)
            is DictResult.ChineseWord -> vocabRepository.saveWord(r.entry, bookId, bookTitle, chapterIndex)
            else -> null
        }
    }

    fun toggleSave(bookId: String, bookTitle: String, chapterIndex: Int) {
        if (saved) return // 已收藏的先不做取消收藏，去生词本删
        viewModelScope.launch {
            val id = saveCurrentResult(bookId, bookTitle, chapterIndex) ?: return@launch
            savedEntryId = id
            saved = true
        }
    }

    /** 生疏/熟悉快捷切换：这个词还没收藏过也能点——点了就顺带收藏，不用先点"加入生词本"再设置。 */
    fun setMastery(bookId: String, bookTitle: String, chapterIndex: Int, level: Int) {
        viewModelScope.launch {
            val id = if (savedEntryId != 0L) savedEntryId else saveCurrentResult(bookId, bookTitle, chapterIndex)
            if (id == null) return@launch
            savedEntryId = id
            saved = true
            vocabRepository.setMastery(id, level)
            masteryLevel = level
        }
    }
}

/**
 * 长按菜单"词典"/分级显色点词弹出的查词卡片：浮在正文上方的一张紧凑圆角卡片（不是占满屏幕的底部抽屉），
 * 按图一的样式——词+音标+分级标签同一行，释义按义项分行（不再挤成一段），有英文原版释义再补一行浅色小字；
 * 下面是本书例句（最多 6 条，含加粗命中词）；最下面一行朗读小按钮在左，生疏/熟悉掌握度切换和
 * "+加入生词本"文字按钮在右，两端对齐。词典数据没下载时提示去设置页下载，不报错。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionaryPopupSheet(
    rawSelection: String,
    bookId: String,
    bookTitle: String,
    chapterIndex: Int,
    onSpeak: (text: String, chineseHint: Boolean, accent: TtsAccent) -> Unit,
    onDismiss: () -> Unit,
    vm: DictionaryPopupViewModel = hiltViewModel(),
) {
    val (word, isChinese) = remember(rawSelection) { DictLookupKey.extract(rawSelection) }
    LaunchedEffect(word, isChinese, bookId) { vm.query(word, isChinese, bookId) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                shadowElevation = 10.dp,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 24.dp)
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}), // 吞掉点击，不让冒泡到外层背景关闭
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        // 喇叭改放到第二行（和音标挨在一起，参考图里的样式），这一行只放词本身
                        Text(word, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f, fill = false))
                        IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(18.dp)) }
                    }
                    when (val r = vm.result) {
                        null -> Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp))
                        }
                        DictResult.DictionaryMissing -> Text(
                            "离线词典还没下载，去「设置 → AI 助手 → 翻译」下载后就能查词了。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        DictResult.NotFound -> Text(
                            "词典里没查到这个词。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        is DictResult.English -> DictionaryEntryBody(
                            phonetic = r.result.entry.phonetic.ifBlank { null },
                            posLine = listOfNotNull(
                                r.result.entry.pos.ifBlank { null },
                                // isForm 时说明这次查的是变形（比如 hoped），释义是它原形 hope 的——
                                // 在这里补一句说明，不然用户会以为字典直接收录了 hoped 这个词条。
                                if (r.result.isForm) "是 ${r.result.entry.word} 的变形" else null,
                            ).joinToString(" · ").ifBlank { null },
                            body = r.result.entry.translation,
                            dualAccent = true,
                            phoneticUk = r.result.entry.phoneticUk,
                            phoneticUs = r.result.entry.phoneticUs,
                            tags = VocabTier.fromTags(r.result.entry.tags.joinToString(" ")),
                            speakText = r.result.entry.word,
                            searchWord = r.result.matchedForm,
                            collins = r.result.entry.collins,
                            oxford = r.result.entry.oxford,
                            definition = r.result.entry.definition.ifBlank { null },
                            chineseHint = false,
                            vm = vm,
                            onSpeak = onSpeak,
                            onSave = { vm.toggleSave(bookId, bookTitle, chapterIndex) },
                            onMastery = { vm.setMastery(bookId, bookTitle, chapterIndex, it) },
                        )
                        is DictResult.ChineseChar -> DictionaryEntryBody(
                            phonetic = r.entry.pinyin.ifBlank { null },
                            posLine = r.entry.radicals.takeIf { it.isNotBlank() }?.let { "部首：$it · ${r.entry.strokes} 画" },
                            body = r.entry.explanation,
                            tags = emptySet(),
                            speakText = r.entry.word,
                            searchWord = r.entry.word,
                            collins = 0,
                            oxford = false,
                            definition = null,
                            chineseHint = true,
                            vm = vm,
                            onSpeak = onSpeak,
                            onSave = { vm.toggleSave(bookId, bookTitle, chapterIndex) },
                            onMastery = { vm.setMastery(bookId, bookTitle, chapterIndex, it) },
                        )
                        is DictResult.ChineseIdiom -> DictionaryEntryBody(
                            phonetic = r.entry.pinyin.ifBlank { null },
                            posLine = null,
                            body = listOfNotNull(
                                r.entry.explanation.takeIf { it.isNotBlank() },
                                r.entry.derivation.takeIf { it.isNotBlank() }?.let { "出处：$it" },
                            ).joinToString("\n"),
                            tags = emptySet(),
                            speakText = r.entry.word,
                            searchWord = r.entry.word,
                            collins = 0,
                            oxford = false,
                            definition = null,
                            chineseHint = true,
                            vm = vm,
                            onSpeak = onSpeak,
                            onSave = { vm.toggleSave(bookId, bookTitle, chapterIndex) },
                            onMastery = { vm.setMastery(bookId, bookTitle, chapterIndex, it) },
                        )
                        is DictResult.ChineseWord -> DictionaryEntryBody(
                            phonetic = null,
                            posLine = null,
                            body = r.entry.explanation,
                            tags = emptySet(),
                            speakText = r.entry.word,
                            searchWord = r.entry.word,
                            collins = 0,
                            oxford = false,
                            definition = null,
                            chineseHint = true,
                            vm = vm,
                            onSpeak = onSpeak,
                            onSave = { vm.toggleSave(bookId, bookTitle, chapterIndex) },
                            onMastery = { vm.setMastery(bookId, bookTitle, chapterIndex, it) },
                        )
                    }
                }
            }
        }
    }
}

/** 把一个 "[医] 婚姻, 结婚" 这种行拆成 (标签, 正文) 两段；没有明显标签就整行当正文，标签为空串。 */
private val SENSE_TAG_REGEX = Regex("^(\\[[^\\]]+\\]|[A-Za-z]{1,6}\\.)\\s*(.*)$")

/** 多条释义分行渲染：ECDICT 的 translation/definition 里不同义项用 \n 分隔，原来挤成一段文字不分行；
 * 这里按行拆开，每行单独占一段，能识别出"n."/"[医]"这种词性/分类前缀的就把前缀标红、和正文分开排版。 */
@Composable
private fun SenseLines(body: String) {
    val lines = remember(body) { body.split("\n").map { it.trim() }.filter { it.isNotEmpty() } }
    if (lines.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { line ->
            val m = SENSE_TAG_REGEX.find(line)
            val tag = m?.groupValues?.get(1)
            val rest = m?.groupValues?.get(2)
            if (tag != null && !rest.isNullOrBlank()) {
                Row {
                    Text(
                        tag,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        // 固定最小宽度，让"adj."/"n."/"[网络]"这些长短不一的标签对齐成一列——
                        // 参考图里牛津/韦氏式词典的排版就是这样，比各行标签长度不一更好扫读。
                        modifier = Modifier.widthIn(min = 38.dp).padding(end = 4.dp),
                    )
                    Text(rest, style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                Text(line, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** 例句里把命中的词加粗高亮，英文按单词边界匹配（大小写不敏感），中文按子串匹配。 */
@Composable
private fun ExampleSentenceText(sentence: String, word: String) {
    val annotated = remember(sentence, word) {
        buildAnnotatedString {
            val isAscii = word.all { it.code < 128 }
            val range = if (isAscii) {
                Regex("\\b" + Regex.escape(word) + "\\b", RegexOption.IGNORE_CASE).find(sentence)?.range
            } else {
                val idx = sentence.indexOf(word)
                if (idx >= 0) idx until (idx + word.length) else null
            }
            if (range == null) {
                append(sentence)
            } else {
                append(sentence.substring(0, range.first))
                withStyle(SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) {
                    append(sentence.substring(range.first, range.last + 1))
                }
                append(sentence.substring(range.last + 1))
            }
        }
    }
    Text(
        annotated,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier
            .padding(vertical = 4.dp)
            .semantics { contentDescription = "例句：$sentence" },
    )
}

/** 英/美双喇叭里的一小格：小标签("英"/"美") + 喇叭 + 音标文字，点击朗读。 */
@Composable
private fun AccentPhoneticChip(label: String, phonetic: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
    ) {
        Icon(Icons.Default.VolumeUp, contentDescription = "朗读（$label 式）", modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(1.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(3.dp))
        Text(phonetic, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "释义/韦氏/WordNet"三个标签——韦氏/WordNet只有查到对应来源的第二份释义才显示，不是固定三个。 */
@Composable
private fun DictSourceTabs(selected: DictTab, hasWebster: Boolean, hasWordnet: Boolean, onSelect: (DictTab) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)) {
        DictSourceTabLabel("释义", selected == DictTab.PRIMARY) { onSelect(DictTab.PRIMARY) }
        if (hasWebster) DictSourceTabLabel("韦氏", selected == DictTab.WEBSTER) { onSelect(DictTab.WEBSTER) }
        if (hasWordnet) DictSourceTabLabel("WordNet", selected == DictTab.WORDNET) { onSelect(DictTab.WORDNET) }
    }
}

@Composable
private fun DictSourceTabLabel(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
    )
}

/** "韦氏"/"WordNet"标签页内容：每条释义一个词性/词形标签+释义正文，WordNet部分有例句的再补上。
 *  这份数据本身就是"一词多条"（不同词性/不同义项各一条），不需要再按行拆分。 */
@Composable
private fun AltDefinitionsList(senses: List<AltDictSense>) {
    if (senses.isEmpty()) {
        Text("这个词在这份词典里没有查到。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        senses.forEach { sense ->
            Column {
                val label = sense.wordtype.ifBlank { sense.pos }
                if (label.isNotBlank()) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(sense.definition, style = MaterialTheme.typography.bodyLarge)
                sense.examples.forEach { ex ->
                    Text(
                        ex,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DictionaryEntryBody(
    phonetic: String?,

    posLine: String?,
    body: String,
    /** 是否展示"英/美"双喇叭栏（只有英文单词=true，中文字/词/成语=false，没有口音概念）。 */
    dualAccent: Boolean = false,
    /** 真实英式IPA（PronounceHow数据源，v5新增）；没有时为空/null，退回用 [phonetic] 这套文字。 */
    phoneticUk: String? = null,
    /** 真实美式IPA，同上规则。 */
    phoneticUs: String? = null,
    tags: Set<VocabTier>,
    speakText: String,
    searchWord: String,
    collins: Int,
    oxford: Boolean,
    definition: String?,
    chineseHint: Boolean,
    vm: DictionaryPopupViewModel,
    onSpeak: (String, Boolean, TtsAccent) -> Unit,
    onSave: () -> Unit,
    onMastery: (Int) -> Unit,
) {
    // 第一行（紧跟在词下面）：英文单词分"英/美"两栏各一个喇叭+音标，参考了其他词典App的样式；
    // 中文字/词/成语只有一个喇叭+拼音，没有口音概念。
    // PronounceHow覆盖到的词（phoneticUk/phoneticUs非空）两栏显示各自真实IPA；
    // 覆盖不到的词（v5前的旧数据、或PronounceHow本身没收录）两栏退回显示同一套 phonetic 文字，
    // 但朗读时仍分别用 Locale.UK / Locale.US，听感上还是有区别（离线词典设计说明第八节8.1的"低成本方案"）。
    if (dualAccent && (!phonetic.isNullOrBlank() || !phoneticUk.isNullOrBlank() || !phoneticUs.isNullOrBlank())) {
        val ukText = phoneticUk?.ifBlank { null } ?: phonetic
        val usText = phoneticUs?.ifBlank { null } ?: phonetic
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            if (!ukText.isNullOrBlank()) AccentPhoneticChip("英", ukText) { onSpeak(speakText, chineseHint, TtsAccent.UK) }
            if (!ukText.isNullOrBlank() && !usText.isNullOrBlank()) Spacer(Modifier.width(16.dp))
            if (!usText.isNullOrBlank()) AccentPhoneticChip("美", usText) { onSpeak(speakText, chineseHint, TtsAccent.US) }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
            IconButton(onClick = { onSpeak(speakText, chineseHint, TtsAccent.US) }, modifier = Modifier.size(26.dp)) {
                Icon(Icons.Default.VolumeUp, contentDescription = "朗读", modifier = Modifier.size(16.dp))
            }
            if (!phonetic.isNullOrBlank()) {
                Spacer(Modifier.width(2.dp))
                Text(phonetic, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    // "释义/韦氏/WordNet"切换标签：只有dualAccent（英文单词）且第二份释义至少有一个来源查到内容才显示；
    // 中文条目、或PronounceHow/CloudBytes都没覆盖到的词，不显示这排标签，维持原来只有一份释义的样子。
    val hasWebster = vm.altDefinitions.webster.isNotEmpty()
    val hasWordnet = vm.altDefinitions.wordnet.isNotEmpty()
    if (dualAccent && (hasWebster || hasWordnet)) {
        Spacer(Modifier.height(6.dp))
        DictSourceTabs(vm.selectedDictTab, hasWebster, hasWordnet, onSelect = { vm.selectDictTab(it) })
    }
    if (vm.selectedDictTab != DictTab.PRIMARY) {
        Spacer(Modifier.height(4.dp))
        AltDefinitionsList(if (vm.selectedDictTab == DictTab.WEBSTER) vm.altDefinitions.webster else vm.altDefinitions.wordnet)
    } else {
        // 第二行：分级标签 + 柯林斯星级 + 牛津核心词——和音标分开一行，不然第一行太挤
        if (tags.isNotEmpty() || collins > 0 || oxford) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
            if (tags.isNotEmpty()) {
                tags.sortedBy { it.ordinal }.take(1).forEach { t ->
                    AssistChip(onClick = {}, label = { Text(t.label, fontSize = 11.sp) }, modifier = Modifier.height(24.dp))
                }
            }
            // 柯林斯星级/牛津3000核心词：ECDICT 原始数据里一直有，v4 起才接进来——常见词才会标，
            // 生僻词这两个字段通常是空/0，不强求每条都显示。
            if (collins > 0 || oxford) {
                if (tags.isNotEmpty()) Spacer(Modifier.width(6.dp))
                if (collins > 0) {
                    Text(
                        "柯林斯" + "★".repeat(collins.coerceIn(1, 5)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                if (collins > 0 && oxford) Spacer(Modifier.width(6.dp))
                if (oxford) {
                    Text("牛津核心词", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                }
            }
            }
        }
        if (!posLine.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(posLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        // 释义分行渲染——解决"多条释义挤成一段文字"的问题
        SenseLines(body)
        // 英文原版释义：ECDICT definition 字段，只有部分词条有；作为补充放在中文释义下面，浅色小字，
        // 不喧宾夺主——查词主要还是看中文翻译，这行纯粹是"想再确认一下英文原意"时的加分项。
        if (!definition.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(definition, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    // 本书例句：已经做好但之前没接进这个卡片的 VocabExampleSearch——用户长按查的这个词，
    // 这本书里别的地方还出现过几次、都是什么句子，一并带出来。
    Spacer(Modifier.height(10.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(4.dp))
        Text(
            if (vm.examples.isNotEmpty()) "本书例句（共 ${vm.examples.size} 处）" else "本书例句",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Spacer(Modifier.height(4.dp))
    when {
        vm.examplesLoading -> CircularProgressIndicator(Modifier.size(16.dp))
        vm.examplesError != null -> Text(
            vm.examplesError!!,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        vm.examples.isEmpty() -> Text(
            "这本书里没找到别的例句。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> vm.examples.forEach { ex -> ExampleSentenceText(ex.sentence, searchWord) }
    }

    Spacer(Modifier.height(10.dp))
    // 最下面一行：朗读小按钮在左，生疏/熟悉掌握度切换居中，"+加入生词本"文字按钮在右
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = { onSpeak(speakText, chineseHint, TtsAccent.US) }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.VolumeUp, contentDescription = "朗读", modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(4.dp))
        listOf(1 to "生疏", 2 to "熟悉").forEach { (level, label) ->
            FilterChip(
                selected = vm.masteryLevel == level,
                onClick = { onMastery(level) },
                label = { Text(label, fontSize = 11.sp) },
                modifier = Modifier.height(28.dp).padding(end = 4.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onSave),
        ) {
            Icon(
                if (vm.saved) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd,
                contentDescription = if (vm.saved) "已在生词本" else "加入生词本",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Text(
                if (vm.saved) "已在生词本" else "加入生词本",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
