package com.ttxp.aisync.ui.components

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Cursor

/** 列头拖动命中区宽度；比可见分隔线宽，便于在高 DPI 桌面环境中准确抓取。 */
private val ColumnResizeHandleWidth = 10.dp

/** 列头拖动手柄的可见分隔线颜色；始终轻量显示，让用户能够发现列宽可调整。 */
private val ColumnResizeDividerColor = Color(0xFFCBD5E1)

/** 横向溢出时底部滚动条占用的高度，不溢出时不会保留这段空间。 */
private val HorizontalTableScrollbarHeight = 10.dp

/**
 * 保存单张表格在当前组合生命周期内的用户列宽偏好。
 *
 * 状态只属于 Compose 内存，不写启动设置或数据库。拖动某列右边界只改变该列的偏好宽度；当偏好
 * 总宽超过视口时，表头和数据区使用同一个横向滚动状态，避免列头与正文错位。
 *
 * @property preferredWidths 各列用户偏好宽度，顺序必须与表头及数据单元格一致。
 * @property minimumWidths 各列最小可读宽度，防止向左拖动后列完全消失。
 */
@Stable
internal class ResizableTableColumnState private constructor(
    private val preferredWidths: SnapshotStateList<Dp>,
    private val minimumWidths: List<Dp>,
) {
    /**
     * 调整指定列宽。
     *
     * @param columnIndex 从 0 开始的列下标，必须落在创建状态时的列范围内。
     * @param horizontalDelta 本次水平拖动距离，正值放大列、负值缩小列，单位为 dp。
     * @throws IndexOutOfBoundsException 当调用方传入不存在的列下标时抛出，表示表头配置错误。
     * @return 无返回值；副作用仅为更新当前组合中的列宽状态，线程限定在 Compose UI 线程。
     */
    fun resizeColumn(columnIndex: Int, horizontalDelta: Dp) {
        preferredWidths[columnIndex] = maxOf(
            preferredWidths[columnIndex] + horizontalDelta,
            minimumWidths[columnIndex],
        )
    }

    /** 根据当前视口解析最终列宽；不足一屏时按偏好比例补齐，超出时保留溢出供横向滚动。 */
    internal fun resolvedWidths(availableWidth: Dp): List<Dp> = resolveResizableTableColumnWidths(
        preferredWidths = preferredWidths,
        minimumWidths = minimumWidths,
        availableWidth = availableWidth,
    )

    companion object {
        /**
         * 创建已校验的列宽状态。
         *
         * @param initialWidths 初始偏好宽度，单位为 dp，不能为空。
         * @param minimumWidths 对应列最小宽度，单位为 dp，数量必须与初始宽度一致。
         * @return 可由表头拖动更新、由表格布局读取的运行期状态。
         * @throws IllegalArgumentException 当列数为空、数量不一致或最小宽度非正数时抛出。
         */
        internal fun create(initialWidths: List<Dp>, minimumWidths: List<Dp>): ResizableTableColumnState {
            require(initialWidths.isNotEmpty()) { "可调整表格至少需要一列。" }
            require(initialWidths.size == minimumWidths.size) { "初始列宽与最小列宽数量必须一致。" }
            require(minimumWidths.all { it > 0.dp }) { "最小列宽必须大于 0dp。" }
            val normalizedWidths = initialWidths.mapIndexed { index, width ->
                maxOf(width, minimumWidths[index])
            }
            return ResizableTableColumnState(normalizedWidths.toMutableStateList(), minimumWidths.toList())
        }
    }
}

/**
 * 在当前组合生命周期内记住一张表的可调整列宽。
 *
 * @param initialWidths 初次组合使用的列宽；后续窗口尺寸变化不会覆盖用户已经拖动的偏好。
 * @param minimumWidths 每列最小宽度，必须与 [initialWidths] 一一对应。
 * @return 当前表格独占的内存状态；离开并销毁页面后自然释放。
 */
@Composable
internal fun rememberResizableTableColumnState(
    initialWidths: List<Dp>,
    minimumWidths: List<Dp>,
): ResizableTableColumnState = remember {
    ResizableTableColumnState.create(initialWidths, minimumWidths)
}

/**
 * 计算视口中的最终列宽。
 *
 * 每列先受自身最小宽度约束。若偏好总宽小于可用宽度，剩余空间按当前偏好比例分配，使常见宽窗口
 * 不留下无意义空白；若偏好总宽大于可用宽度则原样保留，由横向滚动展示全部列。
 *
 * @param preferredWidths 当前用户偏好宽度，单位为 dp。
 * @param minimumWidths 对应最小宽度，单位为 dp。
 * @param availableWidth 扣除固定操作列和行内边距后的视口宽度；负值按 0dp 处理。
 * @return 与输入列顺序一致的不可变最终宽度列表。
 * @throws IllegalArgumentException 当两个列宽列表数量不一致或为空时抛出。
 */
internal fun resolveResizableTableColumnWidths(
    preferredWidths: List<Dp>,
    minimumWidths: List<Dp>,
    availableWidth: Dp,
): List<Dp> {
    require(preferredWidths.isNotEmpty()) { "可调整表格至少需要一列。" }
    require(preferredWidths.size == minimumWidths.size) { "偏好列宽与最小列宽数量必须一致。" }
    val normalized = preferredWidths.mapIndexed { index, width -> maxOf(width, minimumWidths[index]) }
    val preferredTotal = normalized.fold(0.dp, Dp::plus)
    val extraWidth = maxOf(availableWidth, 0.dp) - preferredTotal
    if (extraWidth <= 0.dp) return normalized

    // 归一化后所有宽度均为正数，按当前比例分配空白可保留用户手动建立的相对宽度关系。
    val totalWeight = normalized.sumOf { it.value.toDouble() }.toFloat()
    return normalized.map { width -> width + extraWidth * (width.value / totalWeight) }
}

/**
 * 表头和数据区共用横向滚动状态的表格视口。
 *
 * [nonResizableWidth] 用于行左右内边距、固定操作列等非拖动区域。可调整列不足一屏时自动填满；
 * 超出后底部显示桌面滚动条，鼠标横向滚轮、触控板和拖动滚动条都会同步移动表头与数据区。
 *
 * @param state 当前表格列宽状态。
 * @param nonResizableWidth 固定操作列与行内边距的总宽度，单位为 dp，不得为负。
 * @param modifier 父布局为整张表分配的尺寸，通常需要包含可用高度。
 * @param header 使用最终表宽和列宽绘制表头；不得自行创建独立横向滚动状态。
 * @param body 使用最终表宽和列宽绘制空态或纵向列表；可继续拥有独立纵向滚动。
 */
@Composable
internal fun ResizableHorizontalTable(
    state: ResizableTableColumnState,
    nonResizableWidth: Dp = 0.dp,
    modifier: Modifier = Modifier,
    header: @Composable (rowModifier: Modifier, columnWidths: List<Dp>) -> Unit,
    body: @Composable (bodyModifier: Modifier, columnWidths: List<Dp>) -> Unit,
) {
    require(nonResizableWidth >= 0.dp) { "表格固定宽度不得为负。" }
    val horizontalScrollState = rememberScrollState()
    BoxWithConstraints(modifier = modifier) {
        val columnWidths = state.resolvedWidths(maxOf(maxWidth - nonResizableWidth, 0.dp))
        val tableWidth = columnWidths.fold(nonResizableWidth, Dp::plus)

        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().horizontalScroll(horizontalScrollState)) {
                header(Modifier.width(tableWidth), columnWidths)
            }
            Box(Modifier.fillMaxWidth().weight(1f).horizontalScroll(horizontalScrollState)) {
                body(Modifier.width(tableWidth).fillMaxHeight(), columnWidths)
            }
            if (horizontalScrollState.maxValue > 0) {
                HorizontalScrollbar(
                    adapter = rememberScrollbarAdapter(horizontalScrollState),
                    modifier = Modifier.fillMaxWidth().height(HorizontalTableScrollbarHeight),
                )
            }
        }
    }
}

/**
 * 带右边界拖动手柄的固定宽度表头单元格。
 *
 * @param text 列标题。
 * @param width 当前最终列宽，单位为 dp。
 * @param onResize 拖动增量回调，正值扩大当前列、负值缩小当前列。
 * @param modifier 单元格附加布局修饰符。
 * @param fontSize 标题字号；默认匹配数据密集型列表。
 * @param fontWeight 标题字重。
 * @param color 标题文字颜色。
 */
@Composable
internal fun ResizableTableHeaderCell(
    text: String,
    width: Dp,
    onResize: (Dp) -> Unit,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.SemiBold,
    color: Color = Color.Unspecified,
) {
    val density = LocalDensity.current
    val currentOnResize = rememberUpdatedState(onResize)
    Box(
        modifier = modifier.width(width).fillMaxHeight(),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = text,
            modifier = Modifier.fillMaxWidth().padding(end = ColumnResizeHandleWidth),
            fontSize = fontSize,
            fontWeight = fontWeight,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(ColumnResizeHandleWidth)
                .fillMaxHeight()
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        currentOnResize.value(with(density) { dragAmount.x.toDp() })
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.width(1.dp).fillMaxHeight().background(ColumnResizeDividerColor))
        }
    }
}
