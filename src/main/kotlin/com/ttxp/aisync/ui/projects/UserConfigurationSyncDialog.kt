package com.ttxp.aisync.ui.projects

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.application.UserConfigurationSyncService
import com.ttxp.aisync.domain.ArtifactType
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.domain.UserConfigurationArtifact
import com.ttxp.aisync.domain.UserConfigurationArtifactGroup

/**
 * 用户级跨工具补齐确认框。
 *
 * 主列表按逻辑名称合并后，用户仍需明确选择“以哪一个物理来源为准”和“本次只补齐哪个工具”。
 * 对话框只收集选择并预览目标路径，真正的文件校验和写入全部交给 [UserConfigurationSyncService]。
 *
 * @param group 抽屉中当前逻辑 Skill/MCP 及其全部物理来源。
 * @param service 用于无副作用预览目标路径的用户级同步服务。
 * @param isBusy 是否正在后台执行；忙碌时禁止重复确认和关闭。
 * @param errorMessage 最近一次执行失败的脱敏摘要。
 * @param onDismiss 用户取消本次补齐。
 * @param onConfirm 明确的一个物理来源和一个目标工具。
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun UserConfigurationSyncDialog(
    group: UserConfigurationArtifactGroup,
    service: UserConfigurationSyncService,
    isBusy: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (UserConfigurationArtifact, ToolType) -> Unit,
) {
    val missingTools = remember(group) { ToolType.entries.filterNot(group.tools::contains) }
    var selectedSource by remember(group) { mutableStateOf(group.sources.first()) }
    var selectedTarget by remember(group) { mutableStateOf(missingTools.firstOrNull()) }
    val targetPath = selectedTarget?.let { tool ->
        runCatching { service.previewTargetPath(selectedSource, tool) }.getOrNull()
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("补齐到其他用户级工具") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "“${group.name}”当前存在于 ${group.tools.sortedBy(ToolType::ordinal).joinToString("、", transform = ToolType::displayName)}。",
                    fontSize = 12.sp,
                )
                Text("选择来源", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    group.sources.forEach { source ->
                        FilterChip(
                            selected = selectedSource == source,
                            onClick = { selectedSource = source },
                            label = {
                                Text(
                                    source.tools.sortedBy(ToolType::ordinal)
                                        .joinToString(" + ", transform = ToolType::displayName),
                                )
                            },
                            enabled = !isBusy,
                        )
                    }
                }
                SelectionContainer {
                    Text(
                        selectedSource.path.toString(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text("本次补齐目标", style = MaterialTheme.typography.titleSmall)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    missingTools.forEach { tool ->
                        FilterChip(
                            selected = selectedTarget == tool,
                            onClick = { selectedTarget = tool },
                            label = { Text(tool.displayName) },
                            enabled = !isBusy,
                        )
                    }
                }
                targetPath?.let { path ->
                    SelectionContainer {
                        Text(
                            "目标：$path",
                            modifier = Modifier.padding(top = 2.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                        )
                    }
                }
                Text(
                    if (group.type == ArtifactType.MCP) {
                        "只新增这一个 MCP Server，并保留目标配置中的其它内容。疑似密钥会转换为环境变量引用，不复制明文。"
                    } else {
                        "只创建缺失的 Skill 目录。目标已有不同内容时会停止，不会自动覆盖。"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
                Text(
                    "一次只补齐一个工具，完成并刷新后可继续补齐下一个。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
                errorMessage?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val target = selectedTarget ?: return@TextButton
                    onConfirm(selectedSource, target)
                },
                enabled = !isBusy && selectedTarget != null && targetPath != null,
            ) {
                Text(if (isBusy) "正在补齐…" else "确认补齐")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isBusy) { Text("取消") }
        },
    )
}
