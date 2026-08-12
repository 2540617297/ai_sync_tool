package com.ttxp.aisync.ui.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.ui.artifacts.RuleSideBySideDiff

/**
 * 展示单条 Rule 同步操作的二级只读 Diff 窗口。
 *
 * Diff 已由规划服务按“项目当前 → 同步期望”方向生成，本窗口只负责双栏显示，不访问项目文件、
 * 不重新计算 Hash，也不改变确认窗中的勾选或接管授权。
 *
 * @param operation 已生成且仍属于当前确认批次的 Rule 操作。
 * @param onDismiss 关闭二级窗口的回调，无其它副作用。
 */
@Composable
internal fun RuleSyncDiffWindow(operation: RuleSyncPlanOperation, onDismiss: () -> Unit) {
    val diff = operation.contentDiff
    val dialogState = rememberDialogState(width = 1180.dp, height = 760.dp)
    DialogWindow(
        onCloseRequest = onDismiss,
        state = dialogState,
        title = "Rule 同步差异 · ${operation.artifactName}",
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
                            "${operation.artifactName} → ${operation.targetTool.displayName}",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            operation.targetPath.toString(),
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        diff?.let(::ruleSyncDiffSummary) ?: "当前操作没有可展示的正文 Diff",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = SyncBorder)
                Row(
                    modifier = Modifier.fillMaxWidth().background(Color.White)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Text("项目当前", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Text("同步期望", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                HorizontalDivider(color = SyncBorder)
                if (diff == null) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("当前计划没有正文变化预览。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    RuleSideBySideDiff(diff = diff, modifier = Modifier.weight(1f).fillMaxWidth())
                }
                HorizontalDivider(color = SyncBorder)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "只读预览；查看 Diff 不代表授权接管、覆盖或执行同步。",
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

/** 将正文变化类型与增删统计压缩为窗口顶部摘要；统计不可用时不伪造零值。 */
private fun ruleSyncDiffSummary(diff: com.ttxp.aisync.domain.RuleContentDiff): String {
    val change = when (diff.changeType) {
        RuleContentChangeType.CREATE -> "新增正文"
        RuleContentChangeType.UPDATE -> "更新正文"
        RuleContentChangeType.DELETE -> "删除正文"
        RuleContentChangeType.NO_CHANGE -> "正文无变化"
    }
    val counts = if (diff.addedLineCount != null && diff.removedLineCount != null) {
        "+${diff.addedLineCount} / -${diff.removedLineCount} 行"
    } else {
        "逐行统计不可用"
    }
    return "$change · $counts"
}
