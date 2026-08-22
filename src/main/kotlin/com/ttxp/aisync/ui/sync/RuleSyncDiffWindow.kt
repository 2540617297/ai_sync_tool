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
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.application.UserRuleFileDiffPreview
import com.ttxp.aisync.domain.RuleContentChangeType
import com.ttxp.aisync.domain.RuleSyncPlanOperation
import com.ttxp.aisync.domain.ToolType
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
    val surfaces = remember(operation.contentDiff, operation.auxiliaryContainerDiff) {
        buildList {
            operation.contentDiff?.let { add(RuleDiffSurface("Rule 正文", operation.targetPath.toString(), it)) }
            operation.auxiliaryContainerDiff?.let { add(RuleDiffSurface("AGENTS.md 引用", "AGENTS.md", it)) }
        }
    }
    RuleSyncDiffWindowContent(
        stableKey = "project:${operation.subscriptionId}",
        title = "Rule 同步差异 · ${operation.artifactName}",
        subtitle = "${operation.artifactName} → ${operation.targetTool.displayName}",
        fallbackPath = operation.targetPath.toString(),
        leftLabel = "项目当前",
        surfaces = surfaces,
        error = null,
        onDismiss = onDismiss,
    )
}

/** 用户级 Rule Diff 子窗口的稳定目标；加载结果只能回填仍打开的同一目标。 */
internal data class UserRuleSyncDiffTarget(
    val stableKey: String,
    val artifactName: String,
    val targetTool: ToolType,
    val targetPath: String,
)

/** 用户级 Rule Diff 的异步加载状态；files 与 error 同时为空表示正在重规划并生成预览。 */
internal data class UserRuleSyncDiffWindowState(
    val target: UserRuleSyncDiffTarget,
    val files: List<UserRuleFileDiffPreview>? = null,
    val error: String? = null,
)

/**
 * 展示用户级 Rule 的协议级多文件 Diff。
 *
 * Codex Guidance、AGENTS 引用和清单各占独立页签；Cursor 插件 Rule、manifest 与 ownership 同样
 * 分离。窗口只消费应用服务已经完成旧计划复核后的内存结果，不读取或写入用户目录。
 */
@Composable
internal fun UserRuleSyncDiffWindow(state: UserRuleSyncDiffWindowState, onDismiss: () -> Unit) {
    val surfaces = remember(state.files) {
        state.files?.map { file ->
            RuleDiffSurface(
                label = userRuleDiffRoleLabel(file.role),
                pathLabel = file.path.toString(),
                diff = file.diff,
            )
        }
    }
    RuleSyncDiffWindowContent(
        stableKey = state.target.stableKey,
        title = "Rule 用户级同步差异 · ${state.target.artifactName}",
        subtitle = "${state.target.artifactName} → 当前用户 / ${state.target.targetTool.displayName}",
        fallbackPath = state.target.targetPath,
        leftLabel = "用户当前",
        surfaces = surfaces,
        error = state.error,
        onDismiss = onDismiss,
    )
}

/** Rule 项目级与用户级窗口共用的只读外壳；null surfaces 表示异步加载中。 */
@Composable
private fun RuleSyncDiffWindowContent(
    stableKey: String,
    title: String,
    subtitle: String,
    fallbackPath: String,
    leftLabel: String,
    surfaces: List<RuleDiffSurface>?,
    error: String?,
    onDismiss: () -> Unit,
) {
    // 若 Guidance 正文未变而只有 AGENTS ref 需要修复，打开窗口时直接定位实际变化，避免用户误以为
    // “正文无变化”就是整条 Bundle 无变化；仍可通过页签切回正文核对。
    val firstChangedSurface = surfaces.orEmpty()
        .indexOfFirst { it.diff.changeType != RuleContentChangeType.NO_CHANGE }
        .coerceAtLeast(0)
    var selectedSurfaceIndex by remember(stableKey, surfaces) { mutableIntStateOf(firstChangedSurface) }
    val selectedSurface = surfaces?.getOrNull(selectedSurfaceIndex)
    val dialogState = rememberDialogState(width = 1180.dp, height = 760.dp)
    DialogWindow(
        onCloseRequest = onDismiss,
        state = dialogState,
        title = title,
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
                            subtitle,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            selectedSurface?.pathLabel ?: fallbackPath,
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        selectedSurface?.diff?.let(::ruleSyncDiffSummary) ?: "当前操作没有可展示的 Diff",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = SyncBorder)
                if (surfaces != null && surfaces.size > 1) {
                    SecondaryTabRow(selectedTabIndex = selectedSurfaceIndex) {
                        surfaces.forEachIndexed { index, surface ->
                            Tab(
                                selected = selectedSurfaceIndex == index,
                                onClick = { selectedSurfaceIndex = index },
                                text = { Text(surface.label, fontSize = 11.sp) },
                            )
                        }
                    }
                    HorizontalDivider(color = SyncBorder)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().background(Color.White)
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Text(leftLabel, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Text("同步期望", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                HorizontalDivider(color = SyncBorder)
                if (error != null || surfaces == null || selectedSurface == null) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            when {
                                error != null -> error
                                surfaces == null -> "正在复核用户级 Rule 协议文件并生成只读 Diff…"
                                else -> "当前计划没有可展示的变化预览。"
                            },
                            color = if (error != null) MaterialTheme.colorScheme.error else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                } else {
                    RuleSideBySideDiff(diff = selectedSurface.diff, modifier = Modifier.weight(1f).fillMaxWidth())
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

/** 把稳定协议角色转换为简短页签名；未知新增角色仍安全显示原始角色，不会被静默隐藏。 */
private fun userRuleDiffRoleLabel(role: String): String = when (role) {
    "GUIDANCE", "CLAUDE_RULE", "CURSOR_RULE" -> "Rule 正文"
    "AGENTS" -> "AGENTS 引用"
    "MANIFEST" -> "Rule 清单"
    "USER_MANIFEST" -> "所有权清单"
    "CURSOR_PLUGIN_MANIFEST" -> "插件清单"
    else -> role
}

/** Rule Diff 窗口中的一个只读文件表面；正文与 AGENTS 辅助入口保持各自路径和统计语义。 */
private data class RuleDiffSurface(
    val label: String,
    val pathLabel: String,
    val diff: com.ttxp.aisync.domain.RuleContentDiff,
)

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
