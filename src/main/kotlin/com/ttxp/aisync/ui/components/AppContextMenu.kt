package com.ttxp.aisync.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.contextMenuOpenDetector
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

/** 应用统一右键菜单项的语义颜色；危险动作只改变文字色，不改变点击授权。 */
enum class AppContextMenuTone {
    NORMAL,
    DANGER,
}

/**
 * 应用统一右键菜单中的一项。
 *
 * 一级项可以直接执行 [onClick]，也可以通过 [children] 提供二级菜单，但两者不能同时存在。二级项
 * 当前只允许叶子动作，防止无限嵌套让桌面菜单难以追踪。调用方应使用稳定 [id]，用于悬停状态和测试。
 *
 * @property id 当前菜单内稳定且唯一的身份。
 * @property label 用户可见操作名。
 * @property enabled 是否允许执行；禁用项仍展示以解释能力边界。
 * @property tone 普通或危险文字语义。
 * @property children 二级工具/范围选项；为空表示叶子。
 * @property onClick 叶子点击动作；二级父项固定为空。
 */
data class AppContextMenuItem(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
    val tone: AppContextMenuTone = AppContextMenuTone.NORMAL,
    val children: List<AppContextMenuItem> = emptyList(),
    val onClick: (() -> Unit)? = null,
) {
    init {
        require(id.isNotBlank()) { "右键菜单项 ID 不能为空。" }
        require(label.isNotBlank()) { "右键菜单项名称不能为空。" }
        require(children.isEmpty() || onClick == null) { "二级菜单父项不能同时绑定直接动作。" }
        require(children.all { child -> child.children.isEmpty() }) { "应用右键菜单最多支持两级。" }
    }
}

/**
 * 在指针位置打开应用统一右键菜单。
 *
 * 菜单始终使用固定行高，并在内部预留可容纳最大二级菜单的透明布局范围。只有当前一级项确实包含
 * 子项时才绘制右侧浮层；直接动作不会展示空白提示栏。透明预留范围保证悬停切换时 Popup 几何尺寸
 * 不变，因而不会触发靠近窗口边缘时的反复重定位。右键回调 [onOpen] 在菜单显示前同步执行，列表行
 * 可借此先更新选中高亮。菜单项为空或 [enabled] 为 false 时不会打开。
 *
 * @param key 右键区域稳定身份，变化时关闭旧菜单。
 * @param items 当前上下文菜单结构；打开期间重新组合可刷新 enabled 状态。
 * @param enabled 是否接管右键。
 * @param onOpen 菜单打开前的同步回调，不得执行阻塞 IO。
 * @param content 被右键区域内容。
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun AppContextMenuArea(
    key: Any?,
    items: () -> List<AppContextMenuItem>,
    enabled: Boolean = true,
    onOpen: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    var pointerPosition by remember(key) { mutableStateOf<Offset?>(null) }
    var activeParentId by remember(key) { mutableStateOf<String?>(null) }
    val currentItems = items()
    // contextMenuOpenDetector 的手势监听协程会按稳定业务 key 跨越多次重组。列表删除刷新时，行可能在
    // isBusy=true 阶段重新进入组合；若协程直接捕获该次的 enabled/items/onOpen，界面恢复后仍可能沿用
    // 旧的禁用回调，直到整行被销毁重建。通过最新状态引用读取事件发生时的值，保证连续删除、排序或
    // 局部刷新后无需切换页面，也能立即再次打开右键菜单。
    val latestEnabled by rememberUpdatedState(enabled)
    val latestItems by rememberUpdatedState(currentItems)
    val latestOnOpen by rememberUpdatedState(onOpen)
    Box(
        modifier = Modifier.contextMenuOpenDetector(key = key) { position ->
            if (latestEnabled && latestItems.isNotEmpty()) {
                latestOnOpen()
                activeParentId = null
                pointerPosition = position
            }
        },
    ) {
        content()
        val openPosition = pointerPosition
        if (openPosition != null && currentItems.isNotEmpty()) {
            Popup(
                popupPositionProvider = remember(openPosition) {
                    CursorContextMenuPositionProvider(openPosition)
                },
                onDismissRequest = {
                    pointerPosition = null
                    activeParentId = null
                },
                properties = PopupProperties(focusable = true),
            ) {
                AppContextMenuPanel(
                    items = currentItems,
                    activeParentId = activeParentId,
                    onActiveParentChanged = { activeParentId = it },
                    onLeafClick = { action ->
                        pointerPosition = null
                        activeParentId = null
                        action()
                    },
                )
            }
        }
    }
}

/** 统一右键菜单几何常量；二级栏存在时从首次显示起就预留宽度。 */
private object AppContextMenuDimensions {
    val rowHeight = 38.dp
    val primaryWidth = 228.dp
    val secondaryWidth = 176.dp
    val panelPadding = 6.dp
    /** 主菜单和二级浮层之间保留的视觉间距；指针越过该间距时不会清除已激活父项。 */
    val submenuGap = 4.dp
}

/** 计算固定菜单行数；二级栏额外占一行标题，悬停切换时结果保持不变。 */
internal fun appContextMenuFixedRowCount(items: List<AppContextMenuItem>): Int = maxOf(
    items.size,
    items.maxOfOrNull { item -> if (item.children.isEmpty()) 0 else item.children.size + 1 } ?: 0,
    1,
)

/**
 * 返回当前应展示的二级项。
 *
 * 只有已激活、可用且实际带子项的一级菜单才产生结果；叶子项、禁用父项或过期 ID 均返回空列表，
 * 让渲染层彻底隐藏二级浮层，而不是显示容易被误认为可操作菜单的占位面板。
 */
internal fun appContextMenuActiveChildren(
    items: List<AppContextMenuItem>,
    activeParentId: String?,
): List<AppContextMenuItem> = items.firstOrNull { item ->
    item.id == activeParentId && item.enabled && item.children.isNotEmpty()
}?.children.orEmpty()

/**
 * 统一菜单面板。一级操作始终显示；只有当前操作拥有二级项时才绘制右侧浮层。
 *
 * 外层 [Box] 仍按最大二级项数保持固定尺寸，但未激活区域完全透明。这样既消除了叶子操作右侧的
 * “伪二级菜单”，又保留靠近窗口边缘时稳定的定位结果。
 */
@Composable
private fun AppContextMenuPanel(
    items: List<AppContextMenuItem>,
    activeParentId: String?,
    onActiveParentChanged: (String?) -> Unit,
    onLeafClick: (() -> Unit) -> Unit,
) {
    val hasChildren = items.any { item -> item.children.isNotEmpty() }
    val activeChildren = appContextMenuActiveChildren(items, activeParentId)
    val active = items.firstOrNull { item -> item.id == activeParentId }
        ?.takeIf { activeChildren.isNotEmpty() }
    val rowCount = appContextMenuFixedRowCount(items)
    val panelHeight = AppContextMenuDimensions.rowHeight * rowCount + AppContextMenuDimensions.panelPadding * 2
    val primaryPanelWidth = AppContextMenuDimensions.primaryWidth + AppContextMenuDimensions.panelPadding * 2
    val secondaryPanelWidth = AppContextMenuDimensions.secondaryWidth + AppContextMenuDimensions.panelPadding * 2
    val panelWidth = primaryPanelWidth +
        (if (hasChildren) AppContextMenuDimensions.submenuGap + secondaryPanelWidth else 0.dp)
    Box(Modifier.width(panelWidth).height(panelHeight)) {
        Surface(
            modifier = Modifier.width(primaryPanelWidth)
                .height(AppContextMenuDimensions.rowHeight * items.size + AppContextMenuDimensions.panelPadding * 2),
            shape = RoundedCornerShape(9.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            shadowElevation = 10.dp,
        ) {
            Column(Modifier.width(AppContextMenuDimensions.primaryWidth).fillMaxHeight()) {
                Box(Modifier.padding(AppContextMenuDimensions.panelPadding)) {
                    Column(Modifier.width(AppContextMenuDimensions.primaryWidth)) {
                        items.forEach { item ->
                            AppContextMenuRow(
                                item = item,
                                selected = activeParentId == item.id,
                                trailingArrow = item.children.isNotEmpty(),
                                onHover = {
                                    onActiveParentChanged(
                                        item.id.takeIf { item.children.isNotEmpty() && item.enabled },
                                    )
                                },
                                onClick = {
                                    when {
                                        !item.enabled -> Unit
                                        item.children.isNotEmpty() -> onActiveParentChanged(item.id)
                                        item.onClick != null -> onLeafClick(item.onClick)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (active != null) {
            val secondaryHeight = AppContextMenuDimensions.rowHeight * (activeChildren.size + 1) +
                AppContextMenuDimensions.panelPadding * 2
            Surface(
                modifier = Modifier.offset(x = primaryPanelWidth + AppContextMenuDimensions.submenuGap)
                    .width(secondaryPanelWidth)
                    .height(secondaryHeight),
                shape = RoundedCornerShape(9.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                shadowElevation = 10.dp,
            ) {
                Column(Modifier.padding(AppContextMenuDimensions.panelPadding)) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(AppContextMenuDimensions.rowHeight)
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            active.label,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 10.sp,
                            maxLines = 1,
                        )
                    }
                    activeChildren.forEach { child ->
                        AppContextMenuRow(
                            item = child,
                            selected = false,
                            trailingArrow = false,
                            onHover = {},
                            onClick = {
                                if (child.enabled && child.onClick != null) onLeafClick(child.onClick)
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 单行统一交互：悬停、选中、禁用和危险文字均由主题色表达。 */
@Composable
@OptIn(ExperimentalComposeUiApi::class)
private fun AppContextMenuRow(
    item: AppContextMenuItem,
    selected: Boolean,
    trailingArrow: Boolean,
    onHover: () -> Unit,
    onClick: () -> Unit,
) {
    var hovered by remember(item.id) { mutableStateOf(false) }
    val background = when {
        selected -> MaterialTheme.colorScheme.primaryContainer
        hovered && item.enabled -> MaterialTheme.colorScheme.surfaceVariant
        else -> Color.Transparent
    }
    val foreground = when {
        !item.enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        item.tone == AppContextMenuTone.DANGER -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier.fillMaxWidth().height(AppContextMenuDimensions.rowHeight)
            .background(background, RoundedCornerShape(6.dp))
            .onPointerEvent(PointerEventType.Enter) {
                hovered = true
                onHover()
            }
            .onPointerEvent(PointerEventType.Exit) { hovered = false }
            .clickable(enabled = item.enabled, onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(item.label, color = foreground, fontSize = 11.sp, maxLines = 1)
        if (trailingArrow) Text("›", color = foreground.copy(alpha = 0.72f), fontSize = 13.sp)
    }
}

/**
 * 把局部指针位置转换为窗口 Popup 坐标，并在四周保留安全边距。
 */
internal class CursorContextMenuPositionProvider(
    private val pointerInAnchor: Offset,
    private val windowMarginPx: Int = 8,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val desiredX = anchorBounds.left + pointerInAnchor.x.roundToInt()
        val desiredY = anchorBounds.top + pointerInAnchor.y.roundToInt()
        val maxX = (windowSize.width - popupContentSize.width - windowMarginPx).coerceAtLeast(windowMarginPx)
        val maxY = (windowSize.height - popupContentSize.height - windowMarginPx).coerceAtLeast(windowMarginPx)
        return IntOffset(
            x = desiredX.coerceIn(windowMarginPx, maxX),
            y = desiredY.coerceIn(windowMarginPx, maxY),
        )
    }
}
