package com.ttxp.aisync.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.RuleProjectAgentsEditSnapshot

/**
 * 在 Rule 删除流程内编辑项目 `AGENTS.md` 的受控文本窗口。
 *
 * 本组件只维护内存草稿并回传完整文本；读取与 Hash 复核由应用服务负责，最终确认删除时才由执行器
 * 备份并原子提交。界面明确展示待移除 Guidance 引用，用户可删除人工改写段落并检查项目说明。
 */
@Composable
internal fun RuleProjectAgentsEditorDialog(
    snapshot: RuleProjectAgentsEditSnapshot,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var draft by remember(snapshot.expectedHash) {
        val referenceOffset = snapshot.content.indexOf(snapshot.guidanceReferencePath).coerceAtLeast(0)
        mutableStateOf(
            TextFieldValue(
                text = snapshot.content,
                // 打开即选中首次命中的 Guidance 路径，让长 AGENTS 文件直接定位到待处理引用。
                selection = TextRange(
                    referenceOffset,
                    (referenceOffset + snapshot.guidanceReferencePath.length).coerceAtMost(snapshot.content.length),
                ),
            ),
        )
    }
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("编辑项目 AGENTS.md") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "请删除与下方 Guidance 相关的人工改写引用；其它项目说明请保留。暂存只在内存中重新检查，不会立即修改项目文件。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "待移除引用：${snapshot.guidanceReferencePath}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    snapshot.agentsPath.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().height(380.dp),
                    enabled = !isBusy,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    ),
                    label = { Text("AGENTS.md 完整内容") },
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !isBusy && draft.text != snapshot.content,
                onClick = { onSave(draft.text) },
            ) { Text(if (isBusy) "检查中…" else "暂存并重新检查") }
        },
        dismissButton = {
            Row { TextButton(enabled = !isBusy, onClick = onDismiss) { Text("取消编辑") } }
        },
    )
}
