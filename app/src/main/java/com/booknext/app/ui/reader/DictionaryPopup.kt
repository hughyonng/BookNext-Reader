package com.booknext.app.ui.reader

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.booknext.app.data.repository.VocabRepository
import com.booknext.app.dictionary.ChineseCharEntry
import com.booknext.app.dictionary.ChineseIdiomEntry
import com.booknext.app.dictionary.DictionaryLookup
import com.booknext.app.dictionary.EnglishDictEntry
import com.booknext.app.dictionary.VocabTier
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 从长按选中的原始文字里取出要查的词：英文取第一个连续字母串，中文取前 1~6 个汉字。 */
object DictLookupKey {
    fun extract(raw: String): Pair<String, Boolean> {
        val trimmed = raw.trim()
        val enMatch = Regex("[A-Za-z][A-Za-z'-]*").find(trimmed)
        val hasChinese = trimmed.any { it.code in 0x4E00..0x9FFF }
        if (!hasChinese && enMatch != null) return enMatch.value to false
        if (hasChinese) {
            val chinese = trimmed.filter { it.code in 0x4E00..0x9FFF }
            return chinese.take(6) to true
        }
        return (enMatch?.value ?: trimmed) to false
    }
}

sealed class DictResult {
    data class English(val entry: EnglishDictEntry) : DictResult()
    data class ChineseChar(val entry: ChineseCharEntry) : DictResult()
    data class ChineseIdiom(val entry: ChineseIdiomEntry) : DictResult()
    object NotFound : DictResult()
    object DictionaryMissing : DictResult()
}

@HiltViewModel
class DictionaryPopupViewModel @Inject constructor(
    private val lookup: DictionaryLookup,
    private val vocabRepository: VocabRepository,
) : ViewModel() {
    var result by mutableStateOf<DictResult?>(null)
        private set
    var saved by mutableStateOf(false)
        private set
    private var savedWord: String = ""
    private var savedBookId: String = ""

    fun query(word: String, isChinese: Boolean, bookId: String) {
        result = null
        viewModelScope.launch {
            if (!lookup.isAvailable) {
                result = DictResult.DictionaryMissing
                return@launch
            }
            result = if (isChinese) {
                when {
                    word.length <= 1 -> lookup.lookupChineseChar(word)?.let { DictResult.ChineseChar(it) }
                        ?: DictResult.NotFound
                    else -> lookup.lookupIdiom(word)?.let { DictResult.ChineseIdiom(it) }
                        ?: lookup.lookupChineseChar(word.take(1))?.let { DictResult.ChineseChar(it) }
                        ?: DictResult.NotFound
                }
            } else {
                lookup.lookupEnglish(word)?.let { DictResult.English(it) } ?: DictResult.NotFound
            }
            savedWord = word
            savedBookId = bookId
            saved = vocabRepository.isSaved(word, bookId)
        }
    }

    fun toggleSave(bookId: String, bookTitle: String, chapterIndex: Int) {
        val r = result ?: return
        viewModelScope.launch {
            if (saved) return@launch // 已收藏的先不做取消收藏，去生词本删
            when (r) {
                is DictResult.English -> vocabRepository.saveEnglish(r.entry, bookId, bookTitle, chapterIndex)
                is DictResult.ChineseChar -> vocabRepository.saveChineseChar(r.entry, bookId, bookTitle, chapterIndex)
                is DictResult.ChineseIdiom -> vocabRepository.saveIdiom(r.entry, bookId, bookTitle, chapterIndex)
                else -> return@launch
            }
            saved = true
        }
    }
}

/**
 * 长按菜单"词典"弹出的查词卡片：音标/拼音 + 词性/部首 + 释义 + 分级标记 + 朗读 + 加生词本。
 * 词典数据没下载时提示去设置页下载，不报错。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionaryPopupSheet(
    rawSelection: String,
    bookId: String,
    bookTitle: String,
    chapterIndex: Int,
    onSpeak: (text: String, chineseHint: Boolean) -> Unit,
    onDismiss: () -> Unit,
    vm: DictionaryPopupViewModel = hiltViewModel(),
) {
    val (word, isChinese) = remember(rawSelection) { DictLookupKey.extract(rawSelection) }
    LaunchedEffect(word, isChinese, bookId) { vm.query(word, isChinese, bookId) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(word, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "关闭") }
            }
            when (val r = vm.result) {
                null -> Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp))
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
                    phonetic = r.entry.phonetic.ifBlank { null },
                    posLine = r.entry.pos.ifBlank { null },
                    body = r.entry.translation,
                    tags = VocabTier.fromTags(r.entry.tags.joinToString(" ")),
                    speakText = r.entry.word,
                    chineseHint = false,
                    saved = vm.saved,
                    onSpeak = onSpeak,
                    onSave = { vm.toggleSave(bookId, bookTitle, chapterIndex) },
                )
                is DictResult.ChineseChar -> DictionaryEntryBody(
                    phonetic = r.entry.pinyin.ifBlank { null },
                    posLine = r.entry.radicals.takeIf { it.isNotBlank() }?.let { "部首：$it · ${r.entry.strokes} 画" },
                    body = r.entry.explanation,
                    tags = emptySet(),
                    speakText = r.entry.word,
                    chineseHint = true,
                    saved = vm.saved,
                    onSpeak = onSpeak,
                    onSave = { vm.toggleSave(bookId, bookTitle, chapterIndex) },
                )
                is DictResult.ChineseIdiom -> DictionaryEntryBody(
                    phonetic = r.entry.pinyin.ifBlank { null },
                    posLine = null,
                    body = listOfNotNull(
                        r.entry.explanation.takeIf { it.isNotBlank() },
                        r.entry.derivation.takeIf { it.isNotBlank() }?.let { "出处：$it" },
                    ).joinToString("\n\n"),
                    tags = emptySet(),
                    speakText = r.entry.word,
                    chineseHint = true,
                    saved = vm.saved,
                    onSpeak = onSpeak,
                    onSave = { vm.toggleSave(bookId, bookTitle, chapterIndex) },
                )
            }
        }
    }
}

@Composable
private fun DictionaryEntryBody(
    phonetic: String?,
    posLine: String?,
    body: String,
    tags: Set<VocabTier>,
    speakText: String,
    chineseHint: Boolean,
    saved: Boolean,
    onSpeak: (String, Boolean) -> Unit,
    onSave: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        if (!phonetic.isNullOrBlank()) {
            Text(phonetic, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
        }
        IconButton(onClick = { onSpeak(speakText, chineseHint) }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.VolumeUp, contentDescription = "朗读", modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onSave, modifier = Modifier.size(32.dp)) {
            Icon(
                if (saved) Icons.Default.BookmarkAdded else Icons.Default.BookmarkAdd,
                contentDescription = if (saved) "已在生词本" else "加入生词本",
                tint = if (saved) MaterialTheme.colorScheme.primary else LocalContentColor.current,
            )
        }
    }
    if (tags.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tags.sortedBy { it.ordinal }.forEach { t ->
                AssistChip(onClick = {}, label = { Text(t.label, fontSize = 11.sp) }, modifier = Modifier.height(26.dp))
            }
        }
    }
    if (!posLine.isNullOrBlank()) {
        Spacer(Modifier.height(6.dp))
        Text(posLine, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(10.dp))
    Text(body, style = MaterialTheme.typography.bodyLarge)
}
