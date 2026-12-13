package com.booknext.app.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.booknext.app.voice.OfflineTtsModel
import com.booknext.app.voice.OfflineTtsVoice
import com.booknext.app.voice.OfflineTtsVoices
import com.booknext.app.voice.displayName

@Composable
fun TtsVoicePickerDialog(
    model: OfflineTtsModel,
    selectedSpeakerId: Int,
    onSelect: (Int) -> Unit,
    onPreview: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = OfflineTtsVoices.options(model)
    val recommended = options.filter(OfflineTtsVoice::recommended)
    val others = options.filterNot(OfflineTtsVoice::recommended)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${model.displayName()} · 选择音色") },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (recommended.isNotEmpty()) {
                    item { SectionTitle("推荐音色") }
                    items(recommended, key = { "recommended-${it.speakerId}" }) {
                        VoiceOptionRow(
                            it,
                            it.speakerId == selectedSpeakerId,
                            onSelect = { onSelect(it.speakerId) },
                            onPreview = { onPreview(it.speakerId) },
                        )
                    }
                }
                if (others.isNotEmpty()) {
                    item {
                        Column {
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            SectionTitle("全部音色")
                        }
                    }
                    items(others, key = OfflineTtsVoice::speakerId) {
                        VoiceOptionRow(
                            it,
                            it.speakerId == selectedSpeakerId,
                            onSelect = { onSelect(it.speakerId) },
                            onPreview = { onPreview(it.speakerId) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun VoiceOptionRow(
    voice: OfflineTtsVoice,
    selected: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
) {
    Surface(
        onClick = onSelect,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                voice.label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (selected) {
                Icon(Icons.Default.Check, contentDescription = "当前音色")
            }
            TextButton(onClick = onPreview) { Text("试听") }
        }
    }
}
