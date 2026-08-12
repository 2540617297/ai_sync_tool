package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.ttxp.aisync.domain.RuleCentralComparison
import com.ttxp.aisync.domain.RuleContentDiff
import com.ttxp.aisync.domain.RuleContentDiffLine
import com.ttxp.aisync.domain.RuleContentDiffLineType
import com.ttxp.aisync.domain.RuleSourceFilePreview

/**
 * Rule 物理来源的应用内只读查看窗口。
 *
 * 正文已经由应用服务完成边界、Hash、普通文件、NUL 与严格 UTF-8 校验；本组件只展示当前窗口内存，
 * 不提供编辑、保存或外部链接动作。超出 512 KiB 时明确说明只显示前缀，避免用户误判为完整文件。
 */
@Composable
internal fun RuleSourcePreviewDialog(preview: RuleSourceFilePreview, onDismiss: () -> Unit) {
    DialogWindow(
        onCloseRequest = onDismiss,
        title = "${preview.ruleName} Rule 来源查看",
        state = rememberDialogState(width = 980.dp, height = 720.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${preview.ruleName} Rule 来源查看", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(preview.sourceLabel, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                Text(
                    preview.sourcePath.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (preview.truncated) {
                    Text(
                        "文件超过 512 KiB，当前只展示开头内容；请使用“打开文件夹”核对完整现场。",
                        color = MaterialTheme.colorScheme.tertiary,
                        fontSize = 11.sp,
                    )
                }
                ReadOnlyRuleText(preview.content, Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

/**
 * 展示固定“来源当前值 → 中央 ACTIVE”方向的完整 Rule 双栏对比。
 *
 * 主体按同一行槽位展示逐行 Diff：来源删除行位于左侧红底，中央新增行位于右侧绿底，上下文行在
 * 两侧对齐，未变化的大段内容折叠。Diff 只读且不会反向用作保存来源；关闭窗口即释放正文和 Hash。
 */
@Composable
internal fun RuleCentralComparisonDialog(comparison: RuleCentralComparison, onDismiss: () -> Unit) {
    DialogWindow(
        onCloseRequest = onDismiss,
        title = "${comparison.ruleName} Rule 对比中央制品库",
        state = rememberDialogState(width = 1280.dp, height = 780.dp),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${comparison.ruleName} · 来源当前值 → 中央 ACTIVE", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    ruleDiffSummary(comparison.diff),
                    color = if (comparison.diff.addedLineCount == 0 && comparison.diff.removedLineCount == 0) {
                        Color(0xFF16803C)
                    } else {
                        Color(0xFFB45309)
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RuleComparisonHeader(
                        title = comparison.sourceLabel,
                        path = comparison.sourcePath.toString(),
                        hash = comparison.sourceHash,
                        modifier = Modifier.weight(1f),
                    )
                    RuleComparisonHeader(
                        title = "中央 ACTIVE / ${comparison.centralTitle}",
                        path = "中央不可变 Revision",
                        hash = comparison.centralHash,
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider()
                RuleSideBySideDiff(comparison.diff, Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    }
}

/** 根据可用性和上下文折叠状态生成准确摘要，避免把 null 统计显示成字符串 `null`。 */
private fun ruleDiffSummary(diff: RuleContentDiff): String = when {
    diff.unavailableReason != null -> "逐行 Diff 不可用：${diff.unavailableReason}"
    diff.addedLineCount == 0 && diff.removedLineCount == 0 -> "内容一致，没有逐行差异"
    else -> buildString {
        append("新增 ${diff.addedLineCount ?: 0} 行 · 删除 ${diff.removedLineCount ?: 0} 行")
        if (diff.truncated) append(" · 未变化上下文已折叠或达到展示上限")
    }
}

/**
 * Rule 专用左右对齐 Diff 主体。
 *
 * [RuleContentDiff.lines] 已由应用服务完成 LCS、上下文裁剪和安全上限控制；UI 只把每个逻辑变化行
 * 投影为固定双栏槽位。删除行右侧留空、新增行左侧留空，从而保持变化方向清晰。
 */
@Composable
internal fun RuleSideBySideDiff(diff: RuleContentDiff, modifier: Modifier) {
    Surface(
        modifier = modifier,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(6.dp),
        color = Color(0xFFFAFAFA),
    ) {
        when {
            diff.unavailableReason != null -> Box(Modifier.fillMaxSize().padding(16.dp)) {
                Text(diff.unavailableReason, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
            }
            diff.lines.isEmpty() -> Box(Modifier.fillMaxSize().padding(16.dp)) {
                Text("来源与中央 ACTIVE 内容一致。", color = Color(0xFF16803C), fontSize = 12.sp)
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(diff.lines) { line ->
                    RuleDiffRow(line)
                }
            }
        }
    }
}

/** 单条差异行；两侧共享固定高度，保证行号和正文严格水平对齐。 */
@Composable
private fun RuleDiffRow(line: RuleContentDiffLine) {
    if (line.type == RuleContentDiffLineType.SEPARATOR) {
        Text(
            line.text,
            modifier = Modifier.fillMaxWidth().background(Color(0xFFF1F5F9)).padding(8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
        )
        return
    }
    Row(Modifier.fillMaxWidth().height(26.dp)) {
        val leftVisible = line.type != RuleContentDiffLineType.ADDED
        val rightVisible = line.type != RuleContentDiffLineType.REMOVED
        RuleDiffCell(
            lineNumber = line.beforeLineNumber,
            marker = if (line.type == RuleContentDiffLineType.REMOVED) "−" else " ",
            text = line.text.takeIf { leftVisible }.orEmpty(),
            background = if (line.type == RuleContentDiffLineType.REMOVED) Color(0xFFFFE4E6) else Color(0xFFF8FAFC),
            modifier = Modifier.weight(1f),
        )
        RuleDiffCell(
            lineNumber = line.afterLineNumber,
            marker = if (line.type == RuleContentDiffLineType.ADDED) "+" else " ",
            text = line.text.takeIf { rightVisible }.orEmpty(),
            background = if (line.type == RuleContentDiffLineType.ADDED) Color(0xFFDCFCE7) else Color(0xFFF8FAFC),
            modifier = Modifier.weight(1f),
        )
    }
}

/** Diff 半栏单元格包含固定行号槽、增删标记与可横向滚动的原始文本。 */
@Composable
private fun RuleDiffCell(
    lineNumber: Int?,
    marker: String,
    text: String,
    background: Color,
    modifier: Modifier,
) {
    Row(modifier.background(background).padding(vertical = 4.dp)) {
        Text(
            lineNumber?.toString().orEmpty(),
            modifier = Modifier.width(40.dp).padding(end = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
        )
        Text(
            marker,
            modifier = Modifier.width(18.dp),
            color = when (marker) {
                "+" -> Color(0xFF16803C)
                "−" -> Color(0xFFBE123C)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text,
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            softWrap = false,
            maxLines = 1,
        )
    }
}

/** 双栏标题展示来源、位置与完整 Hash 的可读摘要；Hash 可选择复制但不进入日志。 */
@Composable
private fun RuleComparisonHeader(title: String, path: String, hash: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
        Text(path, fontFamily = FontFamily.Monospace, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        SelectionContainer {
            Text(hash, fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 统一 Rule 只读源码面板；垂直与水平滚动均只影响当前栏。 */
@Composable
private fun ReadOnlyRuleText(content: String, modifier: Modifier) {
    Surface(
        modifier = modifier,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(6.dp),
        color = Color(0xFFFAFAFA),
    ) {
        val vertical = rememberScrollState()
        val horizontal = rememberScrollState()
        SelectionContainer {
            Box(Modifier.fillMaxSize().verticalScroll(vertical).horizontalScroll(horizontal).padding(12.dp)) {
                Text(content, fontFamily = FontFamily.Monospace, fontSize = 11.sp, softWrap = false)
            }
        }
    }
}
