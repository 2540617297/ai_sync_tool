package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.domain.McpEnvFileImportPlan
import com.ttxp.aisync.domain.McpEnvFileValueChoice

/**
 * Cursor `envFile` 的统一逐项决策窗口，供文件、项目发现和用户级导入共同使用。
 *
 * 每一项都要求用户主动选择，不提供会被一键确认带过的默认值。疑似密钥只显示风险提示，不禁用
 * “值”；用户仍可按真实业务含义决定。取消会丢弃当前内存计划和全部选择。
 */
@Composable
internal fun McpEnvFileDecisionDialog(
    plan: McpEnvFileImportPlan,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Map<String, McpEnvFileValueChoice>) -> Unit,
) {
    val choices = remember(plan) { mutableStateMapOf<String, McpEnvFileValueChoice>() }
    val revealed = remember(plan) { mutableStateMapOf<String, Boolean>() }
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("处理 Cursor envFile") },
        text = {
            Column(Modifier.fillMaxWidth().height(480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "为每个变量选择导入方式。选择“值”会把实际值写入中央 Revision、内容 Hash和三端配置；" +
                        "选择“环境变量”会创建或更新 Windows 当前用户变量，中央只保存引用。",
                    fontSize = 12.sp,
                )
                if (plan.shadowedVariableNames.isNotEmpty()) {
                    Text(
                        "以下键已在 MCP env 中显式声明，将保持原配置：${plan.shadowedVariableNames.joinToString()}。",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp,
                    )
                }
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(plan.variables, key = { it.name }) { variable ->
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(variable.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                if (variable.suspectedSecret) {
                                    Text("疑似敏感，仅提示", color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = revealed[variable.name] == true,
                                    onCheckedChange = { revealed[variable.name] = it },
                                )
                                Text(
                                    if (revealed[variable.name] == true) variable.revealValue() else "••••••••",
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                McpEnvFileChoiceOption("值", McpEnvFileValueChoice.LITERAL, choices[variable.name]) {
                                    choices[variable.name] = it
                                }
                                McpEnvFileChoiceOption("环境变量", McpEnvFileValueChoice.USER_ENVIRONMENT, choices[variable.name]) {
                                    choices[variable.name] = it
                                }
                                McpEnvFileChoiceOption("忽略", McpEnvFileValueChoice.IGNORE, choices[variable.name]) {
                                    choices[variable.name] = it
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(choices.toMap()) },
                enabled = !isBusy && choices.size == plan.variables.size,
            ) { Text("确认并导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isBusy) { Text("取消导入") } },
    )
}

/** 单个紧凑单选项；标签点击与圆形控件行为一致。 */
@Composable
private fun McpEnvFileChoiceOption(
    label: String,
    value: McpEnvFileValueChoice,
    selected: McpEnvFileValueChoice?,
    onSelected: (McpEnvFileValueChoice) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected == value, onClick = { onSelected(value) })
        TextButton(onClick = { onSelected(value) }) { Text(label) }
    }
}
