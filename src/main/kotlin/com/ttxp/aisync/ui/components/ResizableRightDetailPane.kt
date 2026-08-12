package com.ttxp.aisync.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Cursor

/** Rule 与 MCP 右侧详情栏首次展开时占可用横向空间的比例。 */
internal const val DEFAULT_RIGHT_DETAIL_FRACTION = 0.39f

/** 详情栏最小比例；保证页签、操作按钮和多行信息仍有可读宽度。 */
internal const val MIN_RIGHT_DETAIL_FRACTION = 0.28f

/** 详情栏最大比例；始终给左侧主列表保留至少 38% 的扫描空间。 */
internal const val MAX_RIGHT_DETAIL_FRACTION = 0.62f

private val DetailPaneHandleWidth = 14.dp
private val CollapsedDetailRailWidth = 42.dp
private val DetailPaneBorder = Color(0xFFE2E8F0)

/**
 * 根据分隔线水平拖动距离计算新的右侧详情比例。
 *
 * 分隔线向右移动时详情栏变窄，因此从当前比例中减去正向位移；向左拖动则扩大详情栏。结果严格
 * 限制在 [MIN_RIGHT_DETAIL_FRACTION] 与 [MAX_RIGHT_DETAIL_FRACTION] 之间，避免任何一侧变成零宽。
 *
 * @param currentFraction 拖动前右侧详情占比。
 * @param horizontalDeltaFraction 本次水平位移占整个分栏容器宽度的比例，向右为正。
 * @return 限幅后的新详情占比；函数无 UI、文件或数据库副作用。
 */
internal fun resizeRightDetailFraction(
    currentFraction: Float,
    horizontalDeltaFraction: Float,
): Float = (currentFraction - horizontalDeltaFraction)
    .coerceIn(MIN_RIGHT_DETAIL_FRACTION, MAX_RIGHT_DETAIL_FRACTION)

/**
 * Rule 与 MCP 共用的“主列表 + 可缩放右侧详情”布局。
 *
 * 展开时，左右内容通过固定命中宽度的分隔线连接，拖动只更新运行期比例。收起时详情内容停止组合，
 * 但父页面持有的选中项、页签和业务数据不被清空；右边只保留窄条恢复入口，让主列表获得其余全部
 * 空间。该组件不持久化尺寸，也不执行任何业务操作。
 *
 * @param collapsed 是否收起为右侧窄条。
 * @param detailFraction 展开时右侧详情比例。
 * @param onDetailFractionChanged 拖动后回传的新比例。
 * @param onExpand 点击右侧窄条后的恢复回调。
 * @param mainContent 左侧主列表；组件传入已经分配尺寸的 Modifier。
 * @param detailContent 右侧详情；组件传入已经分配尺寸的 Modifier。
 * @param modifier 整个分栏区域的父级尺寸。
 */
@Composable
internal fun ResizableRightDetailLayout(
    collapsed: Boolean,
    detailFraction: Float,
    onDetailFractionChanged: (Float) -> Unit,
    onExpand: () -> Unit,
    mainContent: @Composable (Modifier) -> Unit,
    detailContent: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    var layoutWidthPx by remember { mutableIntStateOf(0) }
    /*
     * 宽度只用于把物理像素转换为比例。窗口尺寸变化时保留为 Compose 状态，确保 pointerInput 的
     * 当前回调读取最新值，而不是继续按旧窗口宽度计算拖动距离。
     */
    Row(
        modifier = modifier.onSizeChanged { size -> layoutWidthPx = size.width },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (collapsed) {
            mainContent(Modifier.weight(1f).fillMaxHeight())
            Box(Modifier.width(10.dp))
            CollapsedDetailRail(onExpand)
        } else {
            val safeDetailFraction = detailFraction.coerceIn(
                MIN_RIGHT_DETAIL_FRACTION,
                MAX_RIGHT_DETAIL_FRACTION,
            )
            mainContent(Modifier.weight(1f - safeDetailFraction).fillMaxHeight())
            RightDetailResizeHandle(
                onHorizontalDrag = { horizontalDeltaPx ->
                    if (layoutWidthPx > 0) {
                        onDetailFractionChanged(
                            resizeRightDetailFraction(
                                currentFraction = safeDetailFraction,
                                horizontalDeltaFraction = horizontalDeltaPx / layoutWidthPx,
                            ),
                        )
                    }
                },
            )
            detailContent(Modifier.weight(safeDetailFraction).fillMaxHeight())
        }
    }
}

/**
 * 详情面板标题区使用的收起按钮。
 *
 * 使用方向符号而不是带文字的宽按钮，避免压缩 Rule/MCP 标题；Tooltip 明确说明该动作只收起布局，
 * 不会关闭当前选择。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun CollapseRightDetailButton(onCollapse: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text("收起详情栏") } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onCollapse) {
            Text(">", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 展开状态下位于详情左边缘的水平缩放手柄。 */
@Composable
private fun RightDetailResizeHandle(onHorizontalDrag: (Float) -> Unit) {
    val currentOnHorizontalDrag by rememberUpdatedState(onHorizontalDrag)
    Box(
        modifier = Modifier
            .width(DetailPaneHandleWidth)
            .fillMaxHeight()
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    currentOnHorizontalDrag(dragAmount.x)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(DetailPaneBorder))
    }
}

/**
 * 收起后固定在页面最右侧的恢复窄条。
 *
 * 整条区域可点击，除箭头外还显示纵向“详情”文字，用户无需依赖 Tooltip 才能理解入口。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun CollapsedDetailRail(onExpand: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text("展开详情栏") } },
        state = rememberTooltipState(),
    ) {
        Surface(
            onClick = onExpand,
            modifier = Modifier.width(CollapsedDetailRailWidth).fillMaxHeight(),
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, DetailPaneBorder),
        ) {
            Box(Modifier.fillMaxSize().padding(vertical = 12.dp), contentAlignment = Alignment.TopCenter) {
                Text(
                    "<\n\n详\n情",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
