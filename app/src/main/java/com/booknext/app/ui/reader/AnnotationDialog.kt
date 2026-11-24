package com.booknext.app.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.booknext.app.data.local.db.AnnotationEntity
import java.util.UUID

val HIGHLIGHT_COLORS = HighlightStyles.ALL.map { Color(it.color) to it.label }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnnotationDialog(
    bookId: String,
    selectedText: String,
    locatorJson: String,
    onDismiss: () -> Unit,
    onSave: (AnnotationEntity) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(selectedText.take(50), maxLines = 3,
                style = MaterialTheme.typography.bodyMedium)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("选择颜色：", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HighlightStyles.ALL.forEach { st ->
                        val c = Color(st.color)
                        val name = st.label
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(c)
                                    .border(1.5.dp, Color.Gray, CircleShape)
                                    .clickable {
                                        val ann = AnnotationEntity(
                                            id = UUID.randomUUID().toString(),
                                            bookId = bookId,
                                            locatorJson = locatorJson,
                                            type = if (st.underline) "underline" else "highlight",
                                            color = c.toArgb(),
                                            selectedText = selectedText,
                                        )
                                        onSave(ann)
                                        onDismiss()
                                    }
                            )
                            Text(name, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text("点颜色立即高亮", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
