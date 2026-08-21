package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ttxp.aisync.domain.SkillVariantFileDiff
import com.ttxp.aisync.domain.SkillVariantLineChangeType
import com.ttxp.aisync.domain.SkillVariantLineDiff
import com.ttxp.aisync.ui.components.HashText

/** 左右 Diff 共享浅色边框；组件不能依赖任一页面的私有主题常量。 */
private val SkillDiffBorder = Color(0xFFE2E8F0)

/**
 * 左右栏标题信息。
 *
 * @property title 栏位与来源名称，例如“左侧 · WMS”或“中央 ACTIVE”。
 * @property metadata 工具、版本或内容角色等短摘要。
 * @property path 来源根或项目目标路径；单行省略展示。
 */
internal data class SkillDiffSideDescriptor(
    val title: String,
    val metadata: String,
    val path: String,
)

/**
 * 决定左右变化行在实际业务动作中的增删方向。
 *
 * 制品库“对比所选”把左副本视为 before、右副本视为 after；同步预览虽然视觉上中央位于左侧，
 * 真正动作却是“项目当前（右）→ 中央期望（左）”，因此必须反转红绿和 `+/-`，不能只复用布局。
 */
internal enum class SkillDiffApplyDirection {
    LEFT_TO_RIGHT,
    RIGHT_TO_LEFT,
}

/** 一侧变化行在最终应用动作中的语义；用于稳定决定前缀和红绿背景。 */
internal enum class SkillDiffLineAction {
    ADD,
    REMOVE,
    UNCHANGED,
}

/**
 * 根据栏位和应用方向解析一行是新增还是删除。
 *
 * @param changed 当前侧是否存在独有文本。
 * @param isLeft 当前是否为左栏。
 * @param applyDirection 最终内容从哪一栏应用到哪一栏。
 * @return 未变化行返回 UNCHANGED；来源侧独有行是 REMOVE，目标侧独有行是 ADD。同步窗口使用
 * RIGHT_TO_LEFT，因此中央左侧独有行会被解释为项目将新增。
 */
internal fun resolveSkillDiffLineAction(
    changed: Boolean,
    isLeft: Boolean,
    applyDirection: SkillDiffApplyDirection,
): SkillDiffLineAction {
    if (!changed) return SkillDiffLineAction.UNCHANGED
    val addition = when (applyDirection) {
        SkillDiffApplyDirection.LEFT_TO_RIGHT -> !isLeft
        SkillDiffApplyDirection.RIGHT_TO_LEFT -> isLeft
    }
    return if (addition) SkillDiffLineAction.ADD else SkillDiffLineAction.REMOVE
}

/**
 * 以 IDEA 风格的左右双栏展示同一个 Skill 相对文件。
 *
 * 两侧共用垂直列表以保持行对齐，并共享水平偏移以便同时观察同一列位置；组件只消费已经生成的不可变 Diff，
 * 不读取文件。制品库副本对比和同步计划预览共用本实现，避免两套布局、滚动和对齐逻辑逐渐分叉。
 */
@Composable
internal fun SkillSideBySideFileDiffPanel(
    file: SkillVariantFileDiff,
    left: SkillDiffSideDescriptor,
    right: SkillDiffSideDescriptor,
    applyDirection: SkillDiffApplyDirection,
    modifier: Modifier,
) {
    // 切换文件时回到最左侧，避免沿用上一文件的大偏移后让新文件看起来像正文缺失。
    val horizontalState = remember(file.relativePath) { ScrollState(initial = 0) }
    val verticalState = rememberLazyListState()
    val rows = remember(file) { alignSideBySideLines(file.previewLines) }
    val horizontalTexts = remember(rows, applyDirection) {
        skillDiffHorizontalTexts(rows, applyDirection)
    }
    // 以左右两侧实际最长正文为共同宽度，保证联动滚动范围完全一致，且不会因字符宽度估算偏大
    // 在滚动尾部制造空白。额外 10dp 对应正文两侧各 5dp padding。
    val linkedContentWidth = rememberLinkedDiffTextWidth(horizontalTexts, fontSize = 11.sp) + 10.dp

    Column(modifier) {
        Row(modifier = Modifier.fillMaxWidth().height(54.dp).background(Color(0xFFF8FAFC))) {
            SkillDiffSideHeader(left, file.leftHash, Modifier.weight(1f))
            Box(Modifier.width(1.dp).fillMaxHeight().background(SkillDiffBorder))
            SkillDiffSideHeader(right, file.rightHash, Modifier.weight(1f))
        }
        HorizontalDivider(color = SkillDiffBorder)
        file.previewMessage?.let { message ->
            Text(
                message,
                modifier = Modifier.fillMaxWidth().background(Color(0xFFFFFBEB))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                fontSize = 11.sp,
                color = Color(0xFFB45309),
            )
        }
        if (rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    file.previewMessage ?: "没有可显示的逐行差异。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        } else {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = verticalState,
                    modifier = Modifier.fillMaxSize().padding(end = 12.dp),
                ) {
                    items(rows) { row ->
                        SideBySideDiffRowView(
                            row = row,
                            horizontalState = horizontalState,
                            applyDirection = applyDirection,
                            contentWidth = linkedContentWidth,
                        )
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(verticalState),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
            // 单一滚动条表达“左右联动”；拖动滚动条或在任一正文半栏横向滚动都会同步另一侧。
            HorizontalScrollbar(
                adapter = rememberScrollbarAdapter(horizontalState),
                modifier = Modifier.fillMaxWidth().height(12.dp),
            )
        }
    }
}

/** 紧凑展示一侧来源、文件 Hash 和路径。 */
@Composable
private fun SkillDiffSideHeader(
    descriptor: SkillDiffSideDescriptor,
    fileHash: String?,
    modifier: Modifier,
) {
    Column(modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(descriptor.title, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            Text(descriptor.metadata, color = Color(0xFF64748B), fontSize = 10.sp)
            if (fileHash == null) {
                Text("文件不存在", color = Color(0xFF64748B), fontSize = 10.sp)
            } else {
                HashText(hash = fileHash, visibleCharacters = 10, fontSize = 10.sp)
            }
        }
        Text(
            descriptor.path,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
        )
    }
}

/** 双栏对齐后的单行；替换块会按顺序把左侧旧行与右侧新行配对在同一视觉行。 */
internal data class SideBySideDiffRow(
    val leftLineNumber: Int?,
    val leftText: String?,
    val leftChanged: Boolean,
    val rightLineNumber: Int?,
    val rightText: String?,
    val rightChanged: Boolean,
    val separator: Boolean = false,
)

/**
 * 收集左右两侧最终显示的全部正文，供真实字体宽度测量建立唯一的联动滚动范围。
 *
 * 返回顺序固定为每个视觉行的左侧、右侧；变化前缀和上下文缩进均已包含，确保测量对象与 UI 一致。
 */
internal fun skillDiffHorizontalTexts(
    rows: List<SideBySideDiffRow>,
    applyDirection: SkillDiffApplyDirection,
): List<String> = rows.flatMap { row ->
    listOf(
        renderSkillDiffSideText(row, isLeft = true, applyDirection),
        renderSkillDiffSideText(row, isLeft = false, applyDirection),
    )
}

/**
 * 把统一 Diff 行转换成左右对齐行。
 *
 * 连续变化块分别收集左侧独有行和右侧独有行，再按相对顺序配对；数量不同时以空白占位，保证后续
 * 共同上下文重新对齐。分隔行在两侧同时显示。本转换与最终应用方向无关，红绿语义在渲染时决定。
 */
internal fun alignSideBySideLines(lines: List<SkillVariantLineDiff>): List<SideBySideDiffRow> = buildList {
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        when (line.changeType) {
            SkillVariantLineChangeType.CONTEXT -> {
                add(SideBySideDiffRow(line.leftLineNumber, line.text, false, line.rightLineNumber, line.text, false))
                index++
            }
            SkillVariantLineChangeType.SEPARATOR -> {
                add(SideBySideDiffRow(null, line.text, false, null, line.text, false, separator = true))
                index++
            }
            SkillVariantLineChangeType.LEFT_ONLY, SkillVariantLineChangeType.RIGHT_ONLY -> {
                val leftLines = mutableListOf<SkillVariantLineDiff>()
                val rightLines = mutableListOf<SkillVariantLineDiff>()
                while (index < lines.size &&
                    lines[index].changeType != SkillVariantLineChangeType.CONTEXT &&
                    lines[index].changeType != SkillVariantLineChangeType.SEPARATOR
                ) {
                    when (lines[index].changeType) {
                        SkillVariantLineChangeType.LEFT_ONLY -> leftLines += lines[index]
                        SkillVariantLineChangeType.RIGHT_ONLY -> rightLines += lines[index]
                        SkillVariantLineChangeType.CONTEXT, SkillVariantLineChangeType.SEPARATOR -> Unit
                    }
                    index++
                }
                repeat(maxOf(leftLines.size, rightLines.size)) { changedIndex ->
                    val leftLine = leftLines.getOrNull(changedIndex)
                    val rightLine = rightLines.getOrNull(changedIndex)
                    add(
                        SideBySideDiffRow(
                            leftLineNumber = leftLine?.leftLineNumber,
                            leftText = leftLine?.text,
                            leftChanged = leftLine != null,
                            rightLineNumber = rightLine?.rightLineNumber,
                            rightText = rightLine?.text,
                            rightChanged = rightLine != null,
                        ),
                    )
                }
            }
        }
    }
}

/** 渲染一条左右对齐行；两个内容区绑定同一个水平滚动状态，实现列位置联动。 */
@Composable
private fun SideBySideDiffRowView(
    row: SideBySideDiffRow,
    horizontalState: ScrollState,
    applyDirection: SkillDiffApplyDirection,
    contentWidth: androidx.compose.ui.unit.Dp,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        DiffSideLine(
            lineNumber = row.leftLineNumber,
            text = row.leftText,
            changed = row.leftChanged,
            separator = row.separator,
            isLeft = true,
            applyDirection = applyDirection,
            horizontalState = horizontalState,
            contentWidth = contentWidth,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.width(1.dp).height(22.dp).background(SkillDiffBorder))
        DiffSideLine(
            lineNumber = row.rightLineNumber,
            text = row.rightText,
            changed = row.rightChanged,
            separator = row.separator,
            isLeft = false,
            applyDirection = applyDirection,
            horizontalState = horizontalState,
            contentWidth = contentWidth,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 渲染双栏中的一侧。
 *
 * [applyDirection] 决定变化行是同步动作中的新增还是删除：LEFT_TO_RIGHT 下左红右绿，
 * RIGHT_TO_LEFT 下左绿右红。行号 gutter 固定，正文拥有独立水平滚动。
 */
@Composable
private fun DiffSideLine(
    lineNumber: Int?,
    text: String?,
    changed: Boolean,
    separator: Boolean,
    isLeft: Boolean,
    applyDirection: SkillDiffApplyDirection,
    horizontalState: ScrollState,
    contentWidth: androidx.compose.ui.unit.Dp,
    modifier: Modifier,
) {
    val lineAction = resolveSkillDiffLineAction(changed, isLeft, applyDirection)
    val background = when {
        separator -> Color(0xFFF1F5F9)
        lineAction == SkillDiffLineAction.ADD -> Color(0xFFBBF7D0)
        lineAction == SkillDiffLineAction.REMOVE -> Color(0xFFFECACA)
        text == null -> Color(0xFFF8FAFC)
        else -> Color.Transparent
    }
    Row(modifier = modifier.height(22.dp).background(background), verticalAlignment = Alignment.CenterVertically) {
        Text(
            lineNumber?.toString() ?: "",
            modifier = Modifier.width(44.dp).fillMaxHeight().background(Color(0xFFF8FAFC))
                .padding(end = 7.dp, top = 3.dp),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = Color(0xFF94A3B8),
            maxLines = 1,
            textAlign = TextAlign.End,
        )
        // 每一行的滚动视口仍占满当前半栏，但左右正文都使用全文件实际最长行的共同宽度。这样所有
        // 可见行会报告相同 maxValue，任一侧产生的水平偏移也能无损应用到另一侧。
        Box(modifier = Modifier.weight(1f).fillMaxHeight().horizontalScroll(horizontalState)) {
            Text(
                renderSkillDiffSideText(
                    text = text,
                    separator = separator,
                    lineAction = lineAction,
                ),
                modifier = Modifier.width(contentWidth).padding(horizontal = 5.dp),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                softWrap = false,
                maxLines = 1,
                color = when {
                    lineAction == SkillDiffLineAction.ADD -> Color(0xFF166534)
                    lineAction == SkillDiffLineAction.REMOVE -> Color(0xFF991B1B)
                    else -> Color(0xFF334155)
                },
            )
        }
    }
}

/** 使用指定侧的变化语义生成最终展示文本；宽度计算与 UI 必须共用该函数。 */
private fun renderSkillDiffSideText(
    row: SideBySideDiffRow,
    isLeft: Boolean,
    applyDirection: SkillDiffApplyDirection,
): String {
    val text = if (isLeft) row.leftText else row.rightText
    val changed = if (isLeft) row.leftChanged else row.rightChanged
    return renderSkillDiffSideText(
        text = text,
        separator = row.separator,
        lineAction = resolveSkillDiffLineAction(changed, isLeft, applyDirection),
    )
}

/** 生成一侧行正文，保留现有新增/删除前缀和空白上下文缩进。 */
private fun renderSkillDiffSideText(
    text: String?,
    separator: Boolean,
    lineAction: SkillDiffLineAction,
): String = when {
    separator -> text.orEmpty()
    text == null -> ""
    lineAction == SkillDiffLineAction.ADD -> "+ $text"
    lineAction == SkillDiffLineAction.REMOVE -> "− $text"
    else -> "  $text"
}
