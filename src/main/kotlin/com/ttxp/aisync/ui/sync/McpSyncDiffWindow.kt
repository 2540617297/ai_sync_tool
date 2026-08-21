package com.ttxp.aisync.ui.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.domain.McpCentralComparison
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.ui.artifacts.SkillDiffApplyDirection
import com.ttxp.aisync.ui.artifacts.SkillDiffSideDescriptor
import com.ttxp.aisync.ui.artifacts.SkillSideBySideFileDiffPanel
import com.ttxp.aisync.ui.artifacts.buildMcpCanonicalFileDiff
import java.nio.file.Path

/**
 * MCP 同步 Diff 窗口的稳定目标描述。
 *
 * 项目订阅与一次性用户级计划共用该中立模型；它只决定标题和两栏身份，不包含执行授权、密钥实际值
 * 或共享配置正文。正文必须由应用服务校验旧计划证据后通过 [McpSyncDiffWindowState.comparison] 提供。
 */
internal data class McpSyncDiffTarget(
    val stableKey: String,
    val artifactName: String,
    val targetTool: ToolType,
    val targetPath: Path,
    val targetScopeLabel: String,
    val revisionLabel: String,
)

/**
 * MCP 同步 Diff 的异步加载状态。
 *
 * `comparison == null && error == null` 表示正在加载；错误只保存有界 UI 摘要，关闭窗口后全部释放。
 */
internal data class McpSyncDiffWindowState(
    val target: McpSyncDiffTarget,
    val comparison: McpCentralComparison? = null,
    val error: String? = null,
)

/**
 * 展示单个 MCP Server 从目标当前值到中央 ACTIVE 值的只读 canonical JSON Diff。
 *
 * 窗口不会读取磁盘、解析环境变量或执行 MCP 命令。两侧仅包含当前 Server，Literal 按产品语义可能
 * 可见，SecretRef 只显示引用键；共享配置里的其它 Server 和顶层宿主字段不进入窗口。查看操作不会
 * 改变同步勾选、接管授权或执行状态。
 *
 * @param state 稳定目标、加载中的空结果、成功对比或失败摘要。
 * @param onDismiss 关闭当前只读窗口并释放 canonical 正文。
 */
@Composable
internal fun McpSyncDiffWindow(
    state: McpSyncDiffWindowState,
    onDismiss: () -> Unit,
) {
    val comparison = state.comparison
    val canonicalDiff = remember(comparison?.sourceCanonicalText, comparison?.centralCanonicalText) {
        comparison?.let { value ->
            buildMcpCanonicalFileDiff(value.sourceCanonicalText, value.centralCanonicalText)
        }
    }
    DialogWindow(
        onCloseRequest = onDismiss,
        state = rememberDialogState(width = 1080.dp, height = 740.dp),
        title = "MCP 同步差异 · ${state.target.artifactName}",
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().background(Color(0xFFF8FAFC))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "${state.target.artifactName} → ${state.target.targetTool.displayName}",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            state.target.targetPath.toString(),
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    comparison?.let { value ->
                        Text(
                            "结构化差异 ${value.differences.size} 项",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = SyncBorder)

                when {
                    state.error != null -> Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("无法生成 MCP Diff", color = SyncConflict, fontWeight = FontWeight.Bold)
                            Text(state.error, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                            Text("请关闭窗口并重新生成同步计划。", fontSize = 10.sp)
                        }
                    }

                    comparison == null || canonicalDiff == null -> Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("正在复核 MCP 配置并生成只读 Diff…", fontSize = 11.sp)
                    }

                    else -> Column(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "${state.target.targetScopeLabel}当前值 → 中央 ACTIVE；Literal 可能包含敏感配置，请谨慎复制。",
                            color = SyncPending,
                            fontSize = 10.sp,
                        )
                        SkillSideBySideFileDiffPanel(
                            file = canonicalDiff,
                            left = SkillDiffSideDescriptor(
                                title = state.target.targetScopeLabel,
                                metadata = state.target.targetTool.displayName,
                                path = state.target.targetPath.toString(),
                            ),
                            right = SkillDiffSideDescriptor(
                                title = "中央 ACTIVE",
                                metadata = "Revision ${state.target.revisionLabel}",
                                path = "中央 canonical / mcp.json",
                            ),
                            applyDirection = SkillDiffApplyDirection.LEFT_TO_RIGHT,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }
                }

                HorizontalDivider(color = SyncBorder)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "只读预览；Diff 不包含其它 Server，也不代表授权接管或执行同步。",
                        modifier = Modifier.weight(1f),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}
