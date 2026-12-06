package com.booknext.app.ui.bookshelf

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.booknext.app.data.local.db.BookEntity
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookCard(
    book: BookEntity,
    isSelected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    compact: Boolean = false,
) {
    Column(
        modifier = (if (compact) Modifier.width(72.dp) else Modifier.fillMaxWidth())
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        horizontalAlignment = Alignment.Start,
    ) {
        Box {
            val cardSizeMod = if (compact) Modifier.size(width = 72.dp, height = 98.dp)
            else Modifier.fillMaxWidth().aspectRatio(0.68f)

            Card(
                modifier = cardSizeMod,
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                shape = RoundedCornerShape(8.dp),
                border = if (isSelected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
            ) {
                if (book.coverPath != null) {
                    AsyncImage(model = coverRequest(book), contentDescription = book.title,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    BookSpinePlaceholder(book = book, compact = compact)
                }
            }

            // ── 选中角标 ──────────────────────────────────
            if (isSelected) {
                Box(
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(13.dp)) }
            }

        }
        Spacer(Modifier.height(6.dp))
        if (!compact) {
            Text(book.title, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
            if (book.readingPercent > 0f) {
                Text("${(book.readingPercent * 100).toInt().coerceIn(0, 100)}%",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
