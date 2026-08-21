package com.ttxp.aisync.ui.artifacts

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.awt.Cursor

/** Diff 文件导航栏最小宽度；仍可显示状态色和短文件名，不允许完全消失导致无法切换文件。 */
internal val MinimumDiffFileListWidth = 112.dp

/** Diff 文件导航栏最大宽度；始终把窗口的大部分横向空间留给左右正文。 */
internal val MaximumDiffFileListWidth = 420.dp

/** 分隔线命中宽度；视觉线保持 1dp，但鼠标无需精确命中单个像素。 */
private val DiffFileListResizeHandleWidth = 10.dp

/** Diff 文件列表与正文之间的中性色分隔线。 */
private val DiffFileListDividerColor = Color(0xFFE2E8F0)

/**
 * 根据一次水平拖动计算新的 Diff 文件列表宽度。
 *
 * 向右拖动扩大文件列表，向左拖动缩小；结果始终限制在可用边界，防止导航完全消失或挤占正文。
 * 该函数不持有 Compose、文件或业务状态，可由所有 Skill Diff 窗口和单元测试复用。
 *
 * @param currentWidth 拖动前宽度，单位 dp。
 * @param horizontalDelta 本次水平位移，向右为正，单位 dp。
 * @param minimumWidth 允许的最小宽度，必须不大于 [maximumWidth]。
 * @param maximumWidth 允许的最大宽度。
 * @return 应用于下一次布局的限幅宽度。
 */
internal fun resizeDiffFileListWidth(
    currentWidth: Dp,
    horizontalDelta: Dp,
    minimumWidth: Dp = MinimumDiffFileListWidth,
    maximumWidth: Dp = MaximumDiffFileListWidth,
): Dp {
    require(minimumWidth <= maximumWidth) { "Diff 文件列表最小宽度不能大于最大宽度。" }
    return (currentWidth + horizontalDelta).coerceIn(minimumWidth, maximumWidth)
}

/**
 * Skill Diff 文件列表右边缘的水平拖动手柄。
 *
 * 组件只回传 dp 位移，不持有列表宽度；调用方按具体窗口保存运行期状态。宽命中区、缩放鼠标指针和
 * 常驻细线共同保证操作可发现，拖动不会触发文件选择或任何同步行为。
 */
@Composable
internal fun DiffFileListResizeHandle(onHorizontalDrag: (Dp) -> Unit) {
    val currentOnHorizontalDrag by rememberUpdatedState(onHorizontalDrag)
    val density = LocalDensity.current
    Box(
        modifier = Modifier.width(DiffFileListResizeHandleWidth).fillMaxHeight()
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    currentOnHorizontalDrag(with(density) { dragAmount.x.toDp() })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(DiffFileListDividerColor))
    }
}
