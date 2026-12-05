package com.booknext.app.ui.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

sealed class MdBlock {
    data class Para(val text: String) : MdBlock()
    data class Table(val rows: List<List<String>>) : MdBlock()
}

object MdBlocks {
    fun parse(text: String): List<MdBlock> {
        val lines = text.replace("\r\n", "\n").split('\n')
        val out = ArrayList<MdBlock>()
        val buffer = StringBuilder()
        fun flush() {
            val value = buffer.toString().trim('\n').trimEnd()
            if (value.isNotBlank()) out.add(MdBlock.Para(value))
            buffer.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("|") && line.count { it == '|' } >= 2) {
                flush()
                val rows = ArrayList<List<String>>()
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().trim('|').split('|').map { it.trim() }
                    val separator = cells.all { cell -> cell.isNotEmpty() && cell.all { it == '-' || it == ':' } }
                    if (!separator) rows.add(cells)
                    i++
                }
                if (rows.isNotEmpty()) out.add(MdBlock.Table(rows))
                continue
            }
            buffer.append(lines[i]).append('\n')
            i++
        }
        flush()
        return out
    }
}

@Composable
fun MarkdownBlock(text: String) {
    val blocks = remember(text) { MdBlocks.parse(text) }
    Column {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Para -> Text(mdLite(block.text), style = MaterialTheme.typography.bodyLarge)
                is MdBlock.Table -> Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                ) {
                    Column(Modifier.padding(8.dp)) {
                        block.rows.forEachIndexed { rowIndex, cells ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                cells.forEach { cell ->
                                    Text(
                                        mdLite(cell),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (rowIndex == 0) FontWeight.Bold else null,
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                                    )
                                }
                            }
                            if (rowIndex == 0) HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
