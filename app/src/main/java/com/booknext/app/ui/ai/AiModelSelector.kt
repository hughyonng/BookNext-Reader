package com.booknext.app.ui.ai

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.AiModelOption
import com.booknext.app.ai.AiModelSelection
import com.booknext.app.ai.AiSource

/**
 * 两个页面共用的模型选择行：左侧显示当前在线模型，右侧显示当前本机模型。
 * 不显示“在线/离线”字样，只显示真实模型；点击任意一侧打开对应模型列表。
 */
@Composable
fun AiModelSelector(
    selection: AiModelSelection,
    onlineOptions: List<AiModelOption>,
    localOptions: List<AiModelOption>,
    onSelect: (AiModelSelection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf<AiSource?>(null) }
    val online = onlineOptions.firstOrNull {
        it.selection.providerId == selection.providerId && it.selection.model == selection.model
    } ?: onlineOptions.firstOrNull { it.available } ?: onlineOptions.firstOrNull()
    val local = localOptions.firstOrNull {
        it.selection.localModelId == selection.localModelId
    } ?: localOptions.firstOrNull { it.available } ?: localOptions.firstOrNull()

    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.weight(1f)) {
            ModelSide(
                label = online?.shortLabel ?: "选择在线模型",
                selected = selection.source == AiSource.CLOUD,
                onClick = { menu = AiSource.CLOUD },
            )
            DropdownMenu(expanded = menu == AiSource.CLOUD, onDismissRequest = { menu = null }) {
                if (onlineOptions.isEmpty()) {
                    DropdownMenuItem(text = { Text("还没有可用的在线模型") }, onClick = { menu = null })
                }
                onlineOptions.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(option.label)
                        },
                        leadingIcon = {
                            if (selection.source == AiSource.CLOUD &&
                                selection.key == option.selection.key
                            ) {
                                Icon(Icons.Default.Check, null)
                            }
                        },
                        onClick = {
                            menu = null
                            if (!option.available) {
                                Toast.makeText(
                                    context,
                                    option.unavailableReason.ifBlank { "这个在线模型还不能用" },
                                    Toast.LENGTH_SHORT,
                                ).show()
                                return@DropdownMenuItem
                            }
                            onSelect(option.selection.copy(localModelId = selection.localModelId))
                        },
                    )
                }
            }
        }
        Box(Modifier.weight(1f)) {
            ModelSide(
                label = local?.shortLabel ?: "选择本机模型",
                selected = selection.source == AiSource.LOCAL,
                onClick = { menu = AiSource.LOCAL },
            )
            DropdownMenu(expanded = menu == AiSource.LOCAL, onDismissRequest = { menu = null }) {
                if (localOptions.isEmpty()) {
                    DropdownMenuItem(text = { Text("还没有可用的本机模型") }, onClick = { menu = null })
                }
                localOptions.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(option.label)
                        },
                        leadingIcon = {
                            if (selection.source == AiSource.LOCAL &&
                                selection.key == option.selection.key
                            ) {
                                Icon(Icons.Default.Check, null)
                            }
                        },
                        onClick = {
                            menu = null
                            if (!option.available) {
                                Toast.makeText(
                                    context,
                                    option.unavailableReason.ifBlank { "这个本机模型还不能用" },
                                    Toast.LENGTH_SHORT,
                                ).show()
                                return@DropdownMenuItem
                            }
                            onSelect(
                                option.selection.copy(
                                    providerId = selection.providerId,
                                    model = selection.model,
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelSide(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        tonalElevation = if (selected) 1.dp else 0.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Default.ExpandMore, null, Modifier.heightIn(max = 18.dp))
        }
    }
}
