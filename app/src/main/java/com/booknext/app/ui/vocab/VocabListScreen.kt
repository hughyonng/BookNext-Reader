package com.booknext.app.ui.vocab

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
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
import com.booknext.app.data.local.db.VocabEntryEntity
import com.booknext.app.data.repository.KnowledgeBookContentLoader
import com.booknext.app.data.repository.VocabKind
import com.booknext.app.data.repository.VocabRepository
import com.booknext.app.dictionary.VocabExample
import com.booknext.app.dictionary.VocabExampleSearch
import com.booknext.app.dictionary.VocabTier
import com.booknext.app.ui.reader.TtsController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class VocabListViewModel @Inject constructor(
    private val vocabRepository: VocabRepository,
    private val contentLoader: KnowledgeBookContentLoader,
    private val ttsController: TtsController,
) : ViewModel() {
    val entries: StateFlow<List<VocabEntryEntity>> =
        vocabRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    var examples by mutableStateOf<List<VocabExample>>(emptyList())
        private set
    var examplesLoading by mutableStateOf(false)
        private set
    var examplesError by mutableStateOf<String?>(null)
        private set

    fun loadExamples(entry: VocabEntryEntity) {
        examples = emptyList(); examplesError = null; examplesLoading = true
        viewModelScope.launch {
            try {
                val chapters = contentLoader.load(entry.bookId)
                val pairs = chapters.map { it.index to it.text }
                examples = VocabExampleSearch.findExamples(pairs, entry.word, max = 8, excludeSentence = null)
            } catch (e: Exception) {
                examplesError = "这本书暂时读不到正文例句（${e.message ?: "未知原因"}）"
            } finally {
                examplesLoading = false
            }
        }
    }

    fun speak(entry: VocabEntryEntity) = ttsController.speakOnce(entry.word, entry.kind != VocabKind.ENGLISH)

    fun delete(entry: VocabEntryEntity) = viewModelScope.launch { vocabRepository.delete(entry.id) }

    fun setMastery(entry: VocabEntryEntity, level: Int) = viewModelScope.launch { vocabRepository.setMastery(entry.id, level) }
}

/** 书架顶部「生词本」标签页：全部收藏的生词，按书分组；点开看释义+这本书里的其他例句。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VocabListScreen(onBack: () -> Unit, vm: VocabListViewModel = hiltViewModel()) {
    val entries by vm.entries.collectAsState()
    var detailFor by remember { mutableStateOf<VocabEntryEntity?>(null) }
    var pendingDelete by remember { mutableStateOf<VocabEntryEntity?>(null) }
    val grouped = remember(entries) { entries.groupBy { it.bookId to it.bookTitle } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("生词本 (${entries.size})") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "返回") }
                },
            )
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    "还没有收藏的生词。阅读时长按选中一个词，点「词典」查完后点书签图标就能存进来。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(32.dp),
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                grouped.forEach { (bookKey, list) ->
                    item(key = "header_${bookKey.first}") {
                        Text(
                            bookKey.second.ifBlank { "未知书籍" },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                    items(list, key = { it.id }) { entry ->
                        VocabRow(
                            entry = entry,
                            onClick = { detailFor = entry; vm.loadExamples(entry) },
                            onSpeak = { vm.speak(entry) },
                            onDelete = { pendingDelete = entry },
                        )
                    }
                }
            }
        }
    }

    detailFor?.let { entry ->
        VocabDetailSheet(
            entry = entry,
            examples = vm.examples,
            loading = vm.examplesLoading,
            error = vm.examplesError,
            onSpeak = { vm.speak(entry) },
            onMastery = { vm.setMastery(entry, it) },
            onDismiss = { detailFor = null },
        )
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("从生词本删除？") },
            text = { Text("「${entry.word}」将从生词本移除，不影响书籍本身。") },
            confirmButton = { TextButton(onClick = { vm.delete(entry); pendingDelete = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun VocabRow(
    entry: VocabEntryEntity,
    onClick: () -> Unit,
    onSpeak: () -> Unit,
    onDelete: () -> Unit,
) {
    val tiers = remember(entry.tags) { VocabTier.fromTags(entry.tags) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry.word, style = MaterialTheme.typography.titleMedium)
            Text(
                entry.translation.lineSequence().firstOrNull().orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            if (tiers.isNotEmpty()) {
                Text(
                    tiers.sortedBy { it.ordinal }.joinToString(" · ") { it.label },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        IconButton(onClick = onSpeak) { Icon(Icons.Default.VolumeUp, contentDescription = "朗读") }
        IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "删除") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VocabDetailSheet(
    entry: VocabEntryEntity,
    examples: List<VocabExample>,
    loading: Boolean,
    error: String?,
    onSpeak: () -> Unit,
    onMastery: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.word, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "关闭") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (entry.phonetic.isNotBlank()) {
                    Text(entry.phonetic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                }
                IconButton(onClick = onSpeak) { Icon(Icons.Default.VolumeUp, contentDescription = "朗读") }
            }
            if (entry.pos.isNotBlank()) {
                Text(entry.pos, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Text(entry.translation, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(16.dp))
            Text("掌握度", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.padding(top = 4.dp)) {
                listOf(0 to "未标记", 1 to "生疏", 2 to "熟悉").forEach { (level, label) ->
                    FilterChip(
                        selected = entry.masteryLevel == level,
                        onClick = { onMastery(level) },
                        label = { Text(label, fontSize = 12.sp) },
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("这本书里的其他例句", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            when {
                loading -> CircularProgressIndicator(Modifier.size(24.dp))
                error != null -> Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                examples.isEmpty() -> Text("没找到别的例句。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> examples.forEach { ex ->
                    Text(
                        ex.sentence,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 6.dp).semantics { contentDescription = "例句：${ex.sentence}" },
                    )
                }
            }
        }
    }
}
