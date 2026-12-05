package com.booknext.app.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("BookNext", text))
    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
}

@Composable
fun PeopleListBlock(vm: AiBookSessionViewModel, context: Context) {
    val people by vm.people.collectAsState()
    val summaries by vm.characterSummaries.collectAsState()
    if (people.isEmpty()) return
    var expanded by remember { mutableStateOf<String?>(null) }
    Spacer(Modifier.height(10.dp))
    Text("人物列表", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    people.forEach { card ->
        val name = card.character.name
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(10.dp))
                .clickable { expanded = if (expanded == name) null else name },
        ) {
            Column(Modifier.padding(10.dp)) {
                Text("$name · 出场 ${card.character.appearances} 章", style = MaterialTheme.typography.bodyMedium)
                if (expanded == name) {
                    Spacer(Modifier.height(6.dp))
                    CharacterCardBlock(
                        summaries[name] ?: PeopleUi(card = card, checked = true),
                        onSummarize = { vm.summarizeCharacter(card) },
                    )
                }
            }
        }
    }
}
