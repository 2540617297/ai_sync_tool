package com.ttxp.aisync.ui.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.domain.SkillVariantFileChangeType
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.domain.SyncPlanOperation
import com.ttxp.aisync.domain.ToolType
import com.ttxp.aisync.ui.artifacts.SkillDiffApplyDirection
import com.ttxp.aisync.ui.artifacts.SkillDiffSideDescriptor
import com.ttxp.aisync.ui.artifacts.SkillSideBySideFileDiffPanel
import com.ttxp.aisync.ui.artifacts.DiffFileListResizeHandle
import com.ttxp.aisync.ui.artifacts.resizeDiffFileListWidth

/**
 * Skill Diff 窗口所需的中立目标描述。
 *
 * 项目订阅和一次性用户级计划都可以生成该描述；窗口不依赖订阅 ID，也不会据此执行同步。
 */
internal data class SkillSyncDiffTarget(
    val stableKey: String,
    val artifactName: String,
    val targetTool: ToolType,
    val targetPath: java.nio.file.Path,
    val revisionLabel: String,
    val targetScopeLabel: String,
)

/** Skill 同步 Diff 窗口的加载状态；正文只来自应用服务生成的不可变预览，不在 UI 中读取文件。 */
internal data class SkillSyncDiffWindowState(
    val target: SkillSyncDiffTarget,
    val files: List<SkillVariantFileDiff>? = null,
    val error: String? = null,
)

/** 把项目级 Skill 操作转换为只读 Diff 窗口的中立展示目标。 */
internal fun SyncPlanOperation.toSkillSyncDiffTarget(): SkillSyncDiffTarget = SkillSyncDiffTarget(
    stableKey = "project:$subscriptionId",
    artifactName = artifactName,
    targetTool = targetTool,
    targetPath = targetPath,
    revisionLabel = activeVersionId,
    targetScopeLabel = "项目当前",
)

/** 文件级 Diff 统计，用于窗口顶部快速说明本次同步将新增、覆盖或删除多少文件。 */
internal data class SkillSyncDiffSummary(
    val added: Int,
    val modified: Int,
    val deleted: Int,
) {
    val total: Int
        get() = added + modified + deleted
}

/**
 * 把“中央在左、项目在右”的比较结果转换为同步方向统计。
 *
 * `ONLY_LEFT` 表示中央存在、项目缺失，因此同步后是新增；`ONLY_RIGHT` 表示项目额外文件，因此
 * 同步后是删除。该函数无 IO，可被窗口和单元测试共同使用。
 */
internal fun summarizeSkillSyncDiff(files: List<SkillVariantFileDiff>): SkillSyncDiffSummary =
    SkillSyncDiffSummary(
        added = files.count { file -> file.changeType == SkillVariantFileChangeType.ONLY_LEFT },
        modified = files.count { file -> file.changeType == SkillVariantFileChangeType.MODIFIED },
        deleted = files.count { file -> file.changeType == SkillVariantFileChangeType.ONLY_RIGHT },
    )

/**
 * 展示单条 Skill 同步操作的独立只读 Diff 窗口。
 *
 * 左侧列出全部变化文件，右侧展示所选文本文件的逐行预览；二进制、非 UTF-8、超大文件仍展示
 * 变化类型和两侧 Hash。窗口不提供接管、删除确认或执行按钮，避免“查看差异”被误当作写入授权。
 *
 * @param state 当前操作、异步加载结果或失败摘要。
 * @param onDismiss 关闭窗口；不会改变同步计划和授权勾选状态。
 */
@Composable
internal fun SkillSyncDiffWindow(
    state: SkillSyncDiffWindowState,
    onDismiss: () -> Unit,
) {
    val files = state.files
    var selectedPath by remember(state.target.stableKey, files) {
        mutableStateOf(files?.firstOrNull()?.relativePath)
    }
    // 宽度只在当前 Diff 目标窗口生命周期内保留；打开另一订阅或用户目标时恢复既有默认布局。
    var fileListWidth by remember(state.target.stableKey) { mutableStateOf(270.dp) }
    val selectedFile = files?.firstOrNull { file -> file.relativePath == selectedPath }
    val summary = files?.let(::summarizeSkillSyncDiff)
    val dialogState = rememberDialogState(width = 1180.dp, height = 760.dp)

    DialogWindow(
        onCloseRequest = onDismiss,
        state = dialogState,
        title = "Skill 同步差异 · ${state.target.artifactName}",
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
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
                    summary?.let { value ->
                        Text(
                            "共 ${value.total} 个差异 · 新增 ${value.added} · 修改 ${value.modified} · 删除 ${value.deleted}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
                HorizontalDivider(color = SyncBorder)

                when {
                    state.error != null -> {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("无法生成 Diff", color = SyncConflict, fontWeight = FontWeight.Bold)
                                Text(
                                    state.error,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                )
                                Text("请关闭窗口并重新生成同步计划。", fontSize = 10.sp)
                            }
                        }
                    }

                    files == null -> {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("正在读取中央与项目内容并生成只读 Diff…", fontSize = 11.sp)
                        }
                    }

                    files.isEmpty() -> {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("中央与项目内容一致，没有文件差异。", color = SyncSuccess, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    else -> {
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            LazyColumn(
                                modifier = Modifier.width(fileListWidth).fillMaxHeight().background(Color(0xFFFAFAFA)),
                            ) {
                                items(files, key = SkillVariantFileDiff::relativePath) { file ->
                                    val selected = file.relativePath == selectedPath
                                    val presentation = skillFilePresentation(file.changeType)
                                    Column(
                                        modifier = Modifier.fillMaxWidth()
                                            .background(
                                                if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                            )
                                            .clickable { selectedPath = file.relativePath }
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            file.relativePath,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(presentation.label, color = presentation.color, fontSize = 9.sp)
                                    }
                                }
                            }
                            DiffFileListResizeHandle { horizontalDelta ->
                                fileListWidth = resizeDiffFileListWidth(fileListWidth, horizontalDelta)
                            }
                            selectedFile?.let { file ->
                                // 复用制品库“对比所选”的左右对齐、双水平滚动和共同垂直滚动组件。
                                // 中央在左、项目在右，但写入方向是右→左，所以增删色必须反转。
                                SkillSideBySideFileDiffPanel(
                                    file = file,
                                    left = SkillDiffSideDescriptor(
                                        title = "中央 ACTIVE",
                                        metadata = "同步期望",
                                        path = "Revision ${state.target.revisionLabel}",
                                    ),
                                    right = SkillDiffSideDescriptor(
                                        title = state.target.targetScopeLabel,
                                        metadata = state.target.targetTool.displayName,
                                        path = state.target.targetPath.toString(),
                                    ),
                                    applyDirection = SkillDiffApplyDirection.RIGHT_TO_LEFT,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = SyncBorder)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "只读预览；查看 Diff 不代表授权接管、删除或执行同步。",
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

/** 文件级变化的同步方向文案和颜色。 */
private data class SkillFilePresentation(val label: String, val color: Color)

private fun skillFilePresentation(changeType: SkillVariantFileChangeType): SkillFilePresentation = when (changeType) {
    SkillVariantFileChangeType.ONLY_LEFT -> SkillFilePresentation("同步后新增", SyncSuccess)
    SkillVariantFileChangeType.MODIFIED -> SkillFilePresentation("同步后覆盖修改", SyncPending)
    SkillVariantFileChangeType.ONLY_RIGHT -> SkillFilePresentation("同步后删除", SyncConflict)
}
