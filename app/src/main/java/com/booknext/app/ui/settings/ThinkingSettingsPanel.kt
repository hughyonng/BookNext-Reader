package com.booknext.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.booknext.app.ai.AiProvider
import com.booknext.app.ai.AiThinkingBody
import com.booknext.app.ai.AiThinkingMode

/** 每个在线服务各自保存“开启思考 / 关闭思考”两套请求参数。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThinkingSettingsPanel(
    provider: AiProvider,
    mode: AiThinkingMode,
    enabledBody: String,
    disabledBody: String,
    onModeChange: (AiThinkingMode) -> Unit,
    onBodyChange: (AiThinkingMode, String) -> Unit,
    onReset: () -> Unit,
) {
    var enabledError by remember(provider.id) { mutableStateOf<String?>(null) }
    var disabledError by remember(provider.id) { mutableStateOf<String?>(null) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("思考模式", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "按当前在线服务保存；知识库、问答、翻译和解读共用",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onReset) { Text("恢复默认") }
            }

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                AiThinkingMode.entries.forEachIndexed { index, choice ->
                    val label = when (choice) {
                        AiThinkingMode.ENABLED -> "开启思考"
                        AiThinkingMode.DISABLED -> provider.thinkingDisabledLabel
                    }
                    SegmentedButton(
                        selected = mode == choice,
                        onClick = { onModeChange(choice) },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = AiThinkingMode.entries.size,
                        ),
                    ) {
                        Text(label)
                    }
                }
            }

            if (provider.thinkingNote.isNotBlank()) {
                Text(
                    provider.thinkingNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            ThinkingBodyField(
                title = "开启思考时附加的请求参数",
                value = enabledBody,
                error = enabledError,
                onValueChange = { text ->
                    enabledError = validate(text)
                    onBodyChange(AiThinkingMode.ENABLED, text)
                },
            )
            ThinkingBodyField(
                title = "${provider.thinkingDisabledLabel}时附加的请求参数",
                value = disabledBody,
                error = disabledError,
                onValueChange = { text ->
                    disabledError = validate(text)
                    onBodyChange(AiThinkingMode.DISABLED, text)
                },
            )

            if (enabledBody.isBlank() && disabledBody.isBlank()) {
                Text(
                    "该服务尚未预置参数；可在上面自行填写，留空则使用服务商默认。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (mode == AiThinkingMode.ENABLED && enabledBody.isBlank() ||
                mode == AiThinkingMode.DISABLED && disabledBody.isBlank()
            ) {
                Text(
                    "当前模式不附加参数，将使用服务商默认行为。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ThinkingBodyField(
    title: String,
    value: String,
    error: String?,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(title) },
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        minLines = 2,
        isError = error != null,
        supportingText = {
            Text(error ?: "完整 JSON 对象；也可省略最外层花括号。不能覆盖 model / messages / stream。")
        },
    )
}

private fun validate(raw: String): String? =
    runCatching { AiThinkingBody.parse(raw) }
        .exceptionOrNull()
        ?.message
