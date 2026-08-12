package com.ttxp.aisync.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 验证应用统一右键菜单的层级约束、固定几何和窗口边界定位。
 *
 * 测试只执行纯模型与坐标计算，不创建桌面窗口；目标是防止新增菜单项后再次出现无限嵌套、悬停改变
 * 高度或靠近窗口边缘溢出等交互回归。
 */
class AppContextMenuTest {
    /** 二级父项不能同时直接执行，且三级嵌套必须在进入 UI 前拒绝。 */
    @Test
    fun rejectsAmbiguousActionsAndThirdLevelMenus() {
        val child = AppContextMenuItem("child", "Cursor", onClick = {})
        assertFailsWith<IllegalArgumentException> {
            AppContextMenuItem("parent", "对比", children = listOf(child), onClick = {})
        }
        assertFailsWith<IllegalArgumentException> {
            AppContextMenuItem(
                "root",
                "根操作",
                children = listOf(AppContextMenuItem("middle", "中间", children = listOf(child))),
            )
        }
    }

    /** 固定行数必须预留最大二级菜单高度，悬停切换父项时 Popup 尺寸不会变化。 */
    @Test
    fun reservesRowsForLargestSecondaryMenu() {
        val items = listOf(
            AppContextMenuItem("view", "查看", onClick = {}),
            AppContextMenuItem(
                "compare",
                "对比",
                children = listOf(
                    AppContextMenuItem("codex", "Codex", onClick = {}),
                    AppContextMenuItem("cursor", "Cursor", onClick = {}),
                    AppContextMenuItem("claude", "Claude", onClick = {}),
                ),
            ),
        )

        assertEquals(4, appContextMenuFixedRowCount(items), "二级标题加三个工具需要固定预留四行")
    }

    /** 叶子项或无效父项被激活时不得产生二级内容，只有真实可用父项才展开其具体目标。 */
    @Test
    fun exposesSecondaryItemsOnlyForEnabledParentWithChildren() {
        val children = listOf(AppContextMenuItem("codex", "Codex", onClick = {}))
        val items = listOf(
            AppContextMenuItem("open", "打开文件夹", onClick = {}),
            AppContextMenuItem("compare", "对比", children = children),
            AppContextMenuItem("disabled", "不可用操作", enabled = false, children = children),
        )

        assertTrue(appContextMenuActiveChildren(items, null).isEmpty(), "菜单刚打开时不应显示占位二级栏")
        assertTrue(appContextMenuActiveChildren(items, "open").isEmpty(), "直接动作不应显示二级栏")
        assertTrue(appContextMenuActiveChildren(items, "disabled").isEmpty(), "禁用父项不应显示二级栏")
        assertEquals(children, appContextMenuActiveChildren(items, "compare"))
    }

    /** 指针靠近右下角时菜单整体回退到窗口内，普通位置则保持鼠标锚点。 */
    @Test
    fun clampsPopupToWindowWithoutChangingNormalCursorAnchor() {
        val normal = CursorContextMenuPositionProvider(Offset(20f, 30f)).calculatePosition(
            anchorBounds = IntRect(100, 80, 300, 200),
            windowSize = IntSize(1000, 700),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(300, 240),
        )
        assertEquals(120, normal.x)
        assertEquals(110, normal.y)

        val clamped = CursorContextMenuPositionProvider(Offset(190f, 110f)).calculatePosition(
            anchorBounds = IntRect(700, 500, 900, 620),
            windowSize = IntSize(1000, 700),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(300, 240),
        )
        assertEquals(692, clamped.x)
        assertEquals(452, clamped.y)
    }
}
